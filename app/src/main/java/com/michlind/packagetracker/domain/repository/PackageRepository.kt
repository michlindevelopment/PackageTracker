package com.michlind.packagetracker.domain.repository

import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingResult
import kotlinx.coroutines.flow.Flow

/**
 * Automatic syncs (app resume, hourly worker) leave a package alone if it was
 * looked up more recently than this. Cainiao's bot wall reacts to request
 * volume, and tracking events rarely change within half an hour.
 */
const val AUTO_REFRESH_MIN_AGE_MS = 30L * 60L * 1000L

interface PackageRepository {
    fun getActivePackages(): Flow<List<TrackedPackage>>
    fun getReceivedPackages(): Flow<List<TrackedPackage>>
    fun getNotYetSentPackages(): Flow<List<TrackedPackage>>
    suspend fun getPackageById(id: Long): TrackedPackage?

    /**
     * Synchronous, non-blocking lookup from the in-memory snapshot that is
     * kept warm by the active/received/not-yet-sent flow collectors. Returns
     * null if we haven't seen this id yet in any list emission (e.g.
     * deep-linked from a notification before the home list ever loaded).
     *
     * Used to render Detail immediately when the user taps a card —
     * sidesteps the Room round-trip during the slide animation.
     */
    fun peekById(id: Long): TrackedPackage?
    suspend fun getNonReceivedPackages(): List<TrackedPackage>

    /**
     * Every package that is not received, plus the ones received at or after
     * [receivedSince] (epoch ms). Feeds the Cloud sync snapshot.
     */
    suspend fun getPackagesForSnapshot(receivedSince: Long): List<TrackedPackage>
    /** Every package, received ones included. */
    suspend fun getAllPackages(): List<TrackedPackage>
    suspend fun getPackagesEligibleForRefresh(): List<TrackedPackage>
    suspend fun addPackage(pkg: TrackedPackage): Long
    suspend fun updatePackage(pkg: TrackedPackage)
    suspend fun deletePackage(id: Long)

    /**
     * Makes [uri] the photo of a package, as supplied by the user's
     * assistant. Only where the package has no photo, or its photo also came
     * from the assistant. Returns false when the photo was left alone.
     */
    suspend fun setAssistantPhoto(id: Long, uri: String): Boolean

    /** Undo of [setAssistantPhoto], only while [current] is still the photo. */
    suspend fun restoreAssistantPhoto(id: Long, current: String, previous: String?): Boolean
    suspend fun markAsReceived(id: Long, isReceived: Boolean)

    /**
     * Set (or clear, with null/blank) the user-supplied local-courier
     * tracking number. Used only as an extra needle for SMS scanning.
     *
     * For a combined package (siblings sharing one Cainiao tracking number)
     * this writes to the whole group — one combined parcel is handled by one
     * local courier, so editing it on any sibling updates them all, and every
     * sibling's SMS tab can then match that local-courier TN.
     */
    suspend fun setLocalTrackingNumber(id: Long, trackingNumber: String?)

    /**
     * Snapshot of non-blank local-courier TNs across non-received packages.
     * Used by syncStatus to feed the SMS scanner alongside main TNs.
     */
    suspend fun getActiveLocalTrackingNumbers(): List<String>
    suspend fun trackPackage(trackingNumber: String): Result<TrackingResult>
    suspend fun refreshPackage(id: Long): Result<Boolean>

    /**
     * Refresh all packages sharing [trackingNumber] with a single API call.
     * Returns a map of package id → whether its status changed.
     */
    suspend fun refreshTrackingNumber(trackingNumber: String): Result<Map<Long, Boolean>>

    /**
     * Refresh every package under [trackingNumbers] with ONE Cainiao request
     * for the whole list (the endpoint takes comma-separated numbers).
     * Returns package id → whether its status changed, for the packages
     * Cainiao answered for. Fails only if the request itself failed.
     */
    suspend fun refreshTrackingNumbers(trackingNumbers: List<String>): Result<Map<Long, Boolean>>

    /**
     * Re-read the cached SMS and move packages whose courier texted a pickup
     * notice to Awaiting Pickup (see PickupSms). Call after an SMS scan, so a
     * notice that just arrived shows without waiting for the next Cainiao
     * lookup. Returns the ids whose status changed.
     */
    suspend fun applySmsPickupStatus(): Set<Long>

    suspend fun getByExternalOrderId(externalOrderId: String): TrackedPackage?

    /**
     * Returns the AliExpress orderIds (without the "ali:" prefix) of packages
     * we've already imported AND that already have a tracking number on file.
     * Used by the AliExpress import script to skip the per-order iframe lookup
     * for orders we've already enriched.
     */
    suspend fun getImportedAliOrderIdsWithTracking(): Set<String>

    /** True if any AliExpress-imported package exists — i.e. the user has
     *  connected to AliExpress at least once in the past. */
    suspend fun hasAnyAliOrders(): Boolean

    /**
     * AliExpress-imported packages that are still "To Ship" (status
     * NOT_YET_SENT, not marked received). An import that lists the whole
     * Processing tab without them means the order was cancelled.
     */
    suspend fun getAliNotYetSentPackages(): List<TrackedPackage>

    /** Packages the user's assistant added, received ones included. */
    suspend fun getAssistantPackages(): List<TrackedPackage>

    /**
     * The assistant-added package [packageId] has become an AliExpress order
     * (the caller already saved it as one). Its "add" can no longer be undone,
     * since Undo would delete an imported order. With [absorbedId], that other
     * assistant-added package was the same parcel: it is deleted, and its
     * history and its source key now point at [packageId], so the assistant
     * still cannot add the parcel again.
     */
    suspend fun assistantPackageBecameAliOrder(packageId: Long, absorbedId: Long? = null)

    /**
     * IDs of non-received packages whose tracking number is blank. Used to
     * snapshot which packages had no tracking before a background AliExpress
     * import runs, so afterwards we can refresh only the ones that just got
     * a tracking number.
     */
    suspend fun getBlankTrackingPackageIds(): List<Long>

    /**
     * Map of id → current tracking number for every non-received package.
     * Used by Full Sync: snapshot before, diff after, refresh any package
     * whose tracking number changed (blank → non-blank OR
     * non-blank → different non-blank).
     */
    suspend fun getNonReceivedTrackingSnapshot(): Map<Long, String>

    /**
     * Any one existing package that already shares this tracking number, or
     * null if none. Used when adding a new package that's joining a
     * multi-group, so it can inherit the group's tracking events instead
     * of starting with an empty timeline.
     */
    suspend fun getFirstByTrackingNumber(trackingNumber: String): TrackedPackage?

    /**
     * Every package sharing [trackingNumber] (a combined package), or an
     * empty list for a blank number. The detail screen uses it to show the
     * whole shipment instead of only the package that was tapped.
     */
    suspend fun getPackagesByTrackingNumber(trackingNumber: String): List<TrackedPackage>

    /**
     * Same as [getPackagesByTrackingNumber] but synchronous, from the warm
     * in-memory snapshot. Lets the detail screen know on its very first frame
     * whether it is showing a combined package, so it doesn't flash the
     * single-package layout first.
     */
    fun peekByTrackingNumber(trackingNumber: String): List<TrackedPackage>
}
