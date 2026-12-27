package com.michlind.packagetracker.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * One request of the user's assistant and what became of it: the list on the
 * Personal Assistant page, the approval queue, and what Undo needs.
 */
@Entity(
    tableName = "assistant_activity",
    indices = [Index(value = ["commandId"], unique = true)]
)
data class AssistantActivityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Id of the request document in the cloud. */
    val commandId: String,
    /** set_local_tracking, add_package or update_tracking. */
    val type: String,
    /** awaiting_approval, applied, rejected or undone. */
    val state: String,
    /** Why it was rejected, if it was. */
    val reason: String?,
    val packageId: Long?,
    val packageName: String,
    /** One line saying what was asked, already in display form. */
    val summary: String,
    /** The checked request as a flat JSON object, kept to apply it on approval. */
    val payloadJson: String?,
    /** Values before and after the change as a flat JSON object, for Undo. */
    val undoJson: String?,
    /** When the phone handled it (epoch ms). */
    val createdAt: Long,
    /** The picture address the request gave, if any. */
    val imageUrl: String? = null,
    /** Null until the picture was tried; then "added" or why it was not. */
    val imageResult: String? = null,
    /** The local file that became the package's photo. */
    val imageFile: String? = null,
    /** The photo the package had before, for Undo. */
    val imagePrev: String? = null
)

/**
 * Every id ("shop:order") the assistant has used to add a package. Kept after
 * the package is received or deleted, so the same parcel is never added twice.
 */
@Entity(tableName = "assistant_source_keys")
data class AssistantSourceKeyEntity(
    @PrimaryKey val sourceKey: String,
    val packageId: Long,
    val createdAt: Long
)

@Dao
interface AssistantDao {

    @Query("SELECT * FROM assistant_activity ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun observeActivity(limit: Int): Flow<List<AssistantActivityEntity>>

    @Query("SELECT * FROM assistant_activity WHERE id = :id")
    suspend fun getActivity(id: Long): AssistantActivityEntity?

    @Query("SELECT * FROM assistant_activity WHERE state = :state ORDER BY createdAt ASC, id ASC")
    suspend fun getActivityByState(state: String): List<AssistantActivityEntity>

    @Query("SELECT COUNT(*) FROM assistant_activity WHERE createdAt >= :since")
    suspend fun countActivitySince(since: Long): Int

    // IGNORE: a request that is handled twice (the report to the cloud was
    // lost) must not appear twice.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertActivity(entity: AssistantActivityEntity): Long

    @Query("SELECT * FROM assistant_activity WHERE commandId = :commandId")
    suspend fun getActivityByCommand(commandId: String): AssistantActivityEntity?

    @Query("UPDATE assistant_activity SET state = :state, reason = :reason, packageId = :packageId, packageName = :packageName, undoJson = :undoJson WHERE id = :id")
    suspend fun finishActivity(
        id: Long,
        state: String,
        reason: String?,
        packageId: Long?,
        packageName: String,
        undoJson: String?
    )

    // Applied requests whose picture has not been tried yet.
    @Query(
        "SELECT * FROM assistant_activity WHERE state = 'applied' AND imageUrl IS NOT NULL " +
            "AND imageResult IS NULL AND packageId IS NOT NULL ORDER BY createdAt ASC, id ASC LIMIT :limit"
    )
    suspend fun getPendingPhotos(limit: Int): List<AssistantActivityEntity>

    @Query("UPDATE assistant_activity SET imageResult = :result, imageFile = :file, imagePrev = :prev WHERE id = :id")
    suspend fun setPhotoResult(id: Long, result: String, file: String?, prev: String?)

    // Every picture file a request that can still be undone refers to.
    @Query(
        "SELECT imageFile FROM assistant_activity WHERE imageFile IS NOT NULL " +
            "UNION SELECT imagePrev FROM assistant_activity WHERE imagePrev IS NOT NULL"
    )
    suspend fun getPhotoFilesInUse(): List<String>

    @Query("UPDATE assistant_activity SET state = :state WHERE id = :id")
    suspend fun setActivityState(id: Long, state: String)

    // Keeps the newest :keep rows and everything from the last day (the daily
    // limit is counted from these rows). Requests waiting for approval stay.
    @Query(
        "DELETE FROM assistant_activity WHERE createdAt < :olderThan AND state != 'awaiting_approval' " +
            "AND id NOT IN (SELECT id FROM assistant_activity ORDER BY createdAt DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimActivity(keep: Int, olderThan: Long)

    // A package that became an AliExpress order: its "add" can no longer be undone.
    @Query(
        "UPDATE assistant_activity SET reason = :reason " +
            "WHERE packageId = :packageId AND type = 'add_package' AND state = 'applied'"
    )
    suspend fun markAddsTakenOver(packageId: Long, reason: String)

    // A package was joined into another one: its history and its key follow it.
    @Query("UPDATE assistant_activity SET packageId = :toId WHERE packageId = :fromId")
    suspend fun repointActivity(fromId: Long, toId: Long)

    @Query("UPDATE assistant_source_keys SET packageId = :toId WHERE packageId = :fromId")
    suspend fun repointSourceKeys(fromId: Long, toId: Long)

    @Query("DELETE FROM assistant_activity")
    suspend fun clearActivity()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSourceKey(entity: AssistantSourceKeyEntity)

    @Query("SELECT * FROM assistant_source_keys")
    suspend fun getSourceKeys(): List<AssistantSourceKeyEntity>
}
