package com.michlind.packagetracker.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class TrackingSnapshotRow(
    val id: Long,
    val trackingNumber: String
)

@Dao
interface PackageDao {

    // Tiebreaker on `id DESC`: imported packages start with lastUpdated = 0,
    // so without the tiebreaker SQLite returns them in rowid-ASC order
    // (first-scraped = oldest at top, which inverts the AliExpress listing
    // order). Higher id = more recently inserted = newer on AliExpress.
    @Query("SELECT * FROM packages WHERE isReceived = 0 AND status != 'NOT_YET_SENT' ORDER BY lastUpdated DESC, id DESC")
    fun getActivePackages(): Flow<List<PackageEntity>>

    @Query("SELECT * FROM packages WHERE isReceived = 1 ORDER BY receivedAt DESC, id DESC")
    fun getReceivedPackages(): Flow<List<PackageEntity>>

    @Query("SELECT * FROM packages WHERE status = 'NOT_YET_SENT' AND isReceived = 0 ORDER BY createdAt DESC")
    fun getNotYetSentPackages(): Flow<List<PackageEntity>>

    @Query("SELECT * FROM packages WHERE id = :id")
    suspend fun getById(id: Long): PackageEntity?

    @Query("SELECT * FROM packages WHERE isReceived = 0 AND status != 'NOT_YET_SENT'")
    suspend fun getNonReceivedPackages(): List<PackageEntity>

    // Used by refresh paths (manual + background worker). Includes packages the
    // user marked received early but whose carrier status hasn't actually
    // reached DELIVERED yet — Cainiao may still have new events for them.
    // Excludes NOT_YET_SENT (no real TN to query) and DELIVERED (terminal).
    // A package that only shows DELIVERED because the user's assistant said
    // so, while the carrier itself is not there yet, is still asked about.
    @Query(
        "SELECT * FROM packages WHERE trackingNumber != '' AND status != 'NOT_YET_SENT' " +
            "AND (status != 'DELIVERED' OR (carrierStatus IS NOT NULL AND carrierStatus != 'DELIVERED'))"
    )
    suspend fun getPackagesEligibleForRefresh(): List<PackageEntity>

    // Returns the number of rows changed (0 or 1); see AssistantPhotoSql.
    @Query(AssistantPhotoSql.SET)
    suspend fun setAssistantPhoto(id: Long, uri: String): Int

    @Query(AssistantPhotoSql.RESTORE)
    suspend fun restoreAssistantPhoto(id: Long, current: String, previous: String?): Int

    @Query("SELECT * FROM packages WHERE trackingNumber = :trackingNumber")
    suspend fun getByTrackingNumber(trackingNumber: String): List<PackageEntity>

    @Query("SELECT * FROM packages WHERE externalOrderId = :externalOrderId LIMIT 1")
    suspend fun getByExternalOrderId(externalOrderId: String): PackageEntity?

    @Query("SELECT externalOrderId FROM packages WHERE (externalOrderId LIKE 'ali:%' OR externalOrderId LIKE 'ali-edited:%') AND trackingNumber != ''")
    suspend fun getAliExternalOrderIdsWithTracking(): List<String>

    // Packages the user's assistant added (see ASSISTANT_ORDER_PREFIX).
    @Query("SELECT * FROM packages WHERE externalOrderId LIKE 'assistant:%'")
    suspend fun getAssistantPackages(): List<PackageEntity>

    @Query("SELECT COUNT(*) FROM packages WHERE externalOrderId LIKE 'ali:%'")
    suspend fun countAliPackages(): Int

    // AliExpress-imported orders still awaiting shipment. Candidates for
    // removal when an import no longer lists them (cancelled before shipping).
    @Query("SELECT * FROM packages WHERE externalOrderId LIKE 'ali:%' AND status = 'NOT_YET_SENT' AND isReceived = 0")
    suspend fun getAliNotYetSentPackages(): List<PackageEntity>

    @Query("SELECT id FROM packages WHERE trackingNumber = '' AND isReceived = 0")
    suspend fun getBlankTrackingPackageIds(): List<Long>

    // (id, trackingNumber) for every non-received package — used by Full
    // Sync to diff tracking numbers before/after an import and refresh
    // anything that changed.
    @Query("SELECT id, trackingNumber FROM packages WHERE isReceived = 0")
    suspend fun getNonReceivedTrackingSnapshot(): List<TrackingSnapshotRow>

    // Cloud sync snapshot: everything not received, plus what was received
    // since :receivedSince. Rows from before receivedAt existed (0) fall back
    // to lastUpdated, which marking as received also sets.
    @Query("SELECT * FROM packages WHERE isReceived = 0 OR receivedAt >= :receivedSince OR (receivedAt = 0 AND lastUpdated >= :receivedSince)")
    suspend fun getPackagesForSnapshot(receivedSince: Long): List<PackageEntity>

    // Every package, received ones included: an assistant's request is
    // checked against all of them so nothing is added twice.
    @Query("SELECT * FROM packages")
    suspend fun getAll(): List<PackageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: PackageEntity): Long

    @Update
    suspend fun update(entity: PackageEntity)

    @Delete
    suspend fun delete(entity: PackageEntity)

    @Query("DELETE FROM packages WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE packages SET isReceived = :isReceived, lastUpdated = :now, receivedAt = CASE WHEN :isReceived = 1 THEN :now ELSE 0 END WHERE id = :id")
    suspend fun setReceived(id: Long, isReceived: Boolean, now: Long)

    @Query("UPDATE packages SET localTrackingNumber = :tn WHERE id = :id")
    suspend fun setLocalTrackingNumber(id: Long, tn: String?)

    // Combined packages share one Cainiao tracking number and are handled by
    // a single local courier, so the local-courier TN is a group-level value.
    // Never call with a blank trackingNumber — that would overwrite the local
    // TN of every untracked package at once.
    @Query("UPDATE packages SET localTrackingNumber = :tn WHERE trackingNumber = :trackingNumber")
    suspend fun setLocalTrackingNumberForGroup(trackingNumber: String, tn: String?)

    // Used by HomeViewModel.syncStatus to feed the SMS scanner. Returns the
    // user-supplied local-courier TNs for non-received packages so they're
    // picked up alongside the main Cainiao TNs.
    @Query("SELECT localTrackingNumber FROM packages WHERE isReceived = 0 AND localTrackingNumber IS NOT NULL AND localTrackingNumber != ''")
    suspend fun getActiveLocalTrackingNumbers(): List<String>
}
