package com.michlind.packagetracker.data.repository

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.michlind.packagetracker.BuildConfig
import com.michlind.packagetracker.data.api.CainiaoApiService
import com.michlind.packagetracker.data.api.MockCainiaoResponseGenerator
import com.michlind.packagetracker.data.db.PackageDao
import com.michlind.packagetracker.data.db.PackageEntity
import com.michlind.packagetracker.data.preferences.MockTrackingPreferenceRepository
import com.michlind.packagetracker.domain.model.DestCarrierInfo
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import com.michlind.packagetracker.domain.model.TrackingResult
import com.michlind.packagetracker.domain.repository.PackageRepository
import com.michlind.packagetracker.util.StatusMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PackageRepositoryImpl @Inject constructor(
    private val dao: PackageDao,
    private val api: CainiaoApiService,
    private val gson: Gson,
    private val mockPrefs: MockTrackingPreferenceRepository
) : PackageRepository {

    // Warm snapshot of TrackedPackage by id, populated as a side effect of
    // every flow emission and every getPackageById call. Lets the detail
    // screen render the first frame from memory while the slide animation
    // is still running, instead of waiting on a Room round-trip.
    private val cache = ConcurrentHashMap<Long, TrackedPackage>()

    override fun getActivePackages(): Flow<List<TrackedPackage>> =
        dao.getActivePackages()
            .map { list -> list.map { it.toDomain() } }
            .onEach { warmCache(it) }

    override fun getReceivedPackages(): Flow<List<TrackedPackage>> =
        dao.getReceivedPackages()
            .map { list -> list.map { it.toDomain() } }
            .onEach { warmCache(it) }

    override fun getNotYetSentPackages(): Flow<List<TrackedPackage>> =
        dao.getNotYetSentPackages()
            .map { list -> list.map { it.toDomain() } }
            .onEach { warmCache(it) }

    override suspend fun getPackageById(id: Long): TrackedPackage? =
        dao.getById(id)?.toDomain()?.also { cache[it.id] = it }

    override fun peekById(id: Long): TrackedPackage? = cache[id]

    private fun warmCache(list: List<TrackedPackage>) {
        list.forEach { cache[it.id] = it }
    }

    override suspend fun getNonReceivedPackages(): List<TrackedPackage> =
        dao.getNonReceivedPackages().map { it.toDomain() }

    override suspend fun getPackagesEligibleForRefresh(): List<TrackedPackage> =
        dao.getPackagesEligibleForRefresh().map { it.toDomain() }

    override suspend fun addPackage(pkg: TrackedPackage): Long {
        val entity = pkg.toEntity()
        return dao.insert(entity)
    }

    override suspend fun updatePackage(pkg: TrackedPackage) {
        dao.update(pkg.toEntity())
    }

    override suspend fun deletePackage(id: Long) {
        dao.deleteById(id)
        cache.remove(id)
    }

    override suspend fun markAsReceived(id: Long, isReceived: Boolean) {
        dao.setReceived(id, isReceived, System.currentTimeMillis())
    }

    override suspend fun setLocalTrackingNumber(id: Long, trackingNumber: String?) {
        val normalized = trackingNumber?.trim()?.takeIf { it.isNotEmpty() }
        val pkg = dao.getById(id) ?: return
        if (pkg.trackingNumber.isNotBlank()) {
            // Combined packages share one Cainiao tracking number and one
            // local courier handling the whole combined parcel — so the
            // local-courier TN is a group-level value. Write it to every
            // sibling, otherwise their SMS tab can't observe that TN.
            dao.setLocalTrackingNumberForGroup(pkg.trackingNumber, normalized)
            // Keep the warm cache consistent for every sibling we hold a
            // copy of — the Detail screen reads from peekById on entry.
            cache.forEach { (cid, cached) ->
                if (cached.trackingNumber == pkg.trackingNumber) {
                    cache[cid] = cached.copy(localTrackingNumber = normalized)
                }
            }
        } else {
            // Blank tracking number → standalone package (its own group);
            // a group update keyed on '' would hit every untracked package.
            dao.setLocalTrackingNumber(id, normalized)
            cache[id]?.let { cache[id] = it.copy(localTrackingNumber = normalized) }
        }
    }

    override suspend fun getActiveLocalTrackingNumbers(): List<String> =
        dao.getActiveLocalTrackingNumbers()

    override suspend fun trackPackage(trackingNumber: String): Result<TrackingResult> {
        return try {
            // Test mode (Settings → "Mock Cainiao responses"): skip the real
            // network call and synthesize a randomized but plausible payload.
            // Useful for exercising the UI without tripping Cainiao's
            // anti-bot CAPTCHA from rapid back-to-back requests.
            val response = if (BuildConfig.DEBUG && mockPrefs.enabled.value) {
                // Simulate network latency so the per-card refresh animation
                // is actually visible (the real API takes ~1s; mock gen is
                // instant, which makes the badge animation flash by).
                delay(1500)
                MockCainiaoResponseGenerator.generate(trackingNumber)
            } else {
                api.trackPackage(trackingNumber)
            }
            if (!response.success || response.module.isNullOrEmpty()) {
                return Result.failure(Exception("Tracking number not found"))
            }
            val data = response.module[0]
            val events = data.detailList?.map { trace ->
                TrackingEvent(
                    time = trace.time ?: 0L,
                    timeStr = trace.timeStr.orEmpty(),
                    description = trace.desc.orEmpty(),
                    standardDescription = trace.standerdDesc.orEmpty(),
                    actionCode = trace.actionCode.orEmpty(),
                    groupDescription = trace.group?.nodeDesc,
                    groupCurrentIconUrl = trace.group?.currentIconUrl,
                    groupHistoryIconUrl = trace.group?.historyIconUrl
                )
            } ?: emptyList()

            // Hand the whole trace (newest-first) to the mapper — it does its
            // own advisory filtering, customs anchoring and milestone floor,
            // so nothing is discarded before it gets a look.
            val status = StatusMapper.deriveStatus(
                actionCodes = events.map { it.actionCode },
                progressRate = data.processInfo?.progressRate,
                apiStatus = data.status
            )

            val destCarrier = data.destCpInfo?.let { cp ->
                val name = cp.cpName?.trim().orEmpty()
                if (name.isBlank()) null
                else DestCarrierInfo(
                    name = name,
                    phone = cp.phone?.trim()?.ifBlank { null },
                    url = cp.url?.trim()?.ifBlank { null },
                    email = cp.email?.trim()?.ifBlank { null }
                )
            }

            // Captured for the hidden debug screen. Re-serialize the parsed
            // response (we don't have the raw bytes — Retrofit/Gson consume
            // them). Loses any fields we don't model in CainiaoModels but
            // covers every field the UI actually depends on.
            val rawApiJson = runCatching { gson.toJson(response) }.getOrNull()

            Result.success(
                TrackingResult(
                    status = status,
                    statusDescription = data.statusDesc.orEmpty(),
                    events = events,
                    estimatedDeliveryTime = data.estimatedDeliveryTime,
                    daysInTransit = data.daysNumber?.replace("\t", " "),
                    originCountry = data.originCountry,
                    destCountry = data.destCountry,
                    progressRate = data.processInfo?.progressRate,
                    destCarrier = destCarrier,
                    rawApiJson = rawApiJson
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun refreshPackage(id: Long): Result<Boolean> {
        val existing = dao.getById(id) ?: return Result.failure(Exception("Package not found"))
        return refreshTrackingNumber(existing.trackingNumber).map { changes ->
            changes[id] ?: false
        }
    }

    override suspend fun getByExternalOrderId(externalOrderId: String): TrackedPackage? =
        dao.getByExternalOrderId(externalOrderId)?.toDomain()

    override suspend fun getImportedAliOrderIdsWithTracking(): Set<String> =
        dao.getAliExternalOrderIdsWithTracking()
            .asSequence()
            // "ali:<id>" or "ali-edited:<id>"; the id itself is digits only.
            .map { it.substringAfter(':') }
            .filter { it.isNotBlank() }
            .toSet()

    override suspend fun hasAnyAliOrders(): Boolean = dao.countAliPackages() > 0

    override suspend fun getAliNotYetSentPackages(): List<TrackedPackage> =
        dao.getAliNotYetSentPackages().map { it.toDomain() }

    override suspend fun getBlankTrackingPackageIds(): List<Long> =
        dao.getBlankTrackingPackageIds()

    override suspend fun getNonReceivedTrackingSnapshot(): Map<Long, String> =
        dao.getNonReceivedTrackingSnapshot().associate { it.id to it.trackingNumber }

    override fun peekByTrackingNumber(trackingNumber: String): List<TrackedPackage> =
        if (trackingNumber.isBlank()) emptyList()
        else cache.values.filter { it.trackingNumber == trackingNumber }

    override suspend fun getPackagesByTrackingNumber(trackingNumber: String): List<TrackedPackage> =
        if (trackingNumber.isBlank()) emptyList()
        else dao.getByTrackingNumber(trackingNumber).map { it.toDomain() }

    override suspend fun getFirstByTrackingNumber(trackingNumber: String): TrackedPackage? =
        dao.getByTrackingNumber(trackingNumber).firstOrNull()?.toDomain()

    override suspend fun refreshTrackingNumber(trackingNumber: String): Result<Map<Long, Boolean>> {
        // A blank number means "not shipped yet". Never ask Cainiao about it,
        // and never fan the answer out to every other untracked package (the
        // blank key matches all of them).
        if (trackingNumber.isBlank()) return Result.failure(Exception("No tracking number yet"))
        if (dao.getByTrackingNumber(trackingNumber).isEmpty()) {
            return Result.failure(Exception("Package not found"))
        }
        return trackPackage(trackingNumber).map { tracking ->
            // Read the rows AFTER the network call. The call takes seconds, and
            // writing back a copy read before it would silently undo anything
            // the user did meanwhile (mark received, rename, attach a photo).
            val existingRows = dao.getByTrackingNumber(trackingNumber)
            val now = System.currentTimeMillis()
            val eventsJson = gson.toJson(tracking.events)
            val firstEvent = tracking.events.firstOrNull()
            existingRows.associate { existing ->
                val statusChanged = existing.status != tracking.status.name
                // Once Cainiao reports DELIVERED, automatically promote the
                // package to "received" so it leaves the active list — saves
                // the user from manually flipping the toggle on every parcel.
                val nowDelivered = tracking.status == PackageStatus.DELIVERED
                val updated = existing.copy(
                    status = tracking.status.name,
                    statusDescription = tracking.statusDescription,
                    lastEventDescription = firstEvent?.description.orEmpty(),
                    lastEventTime = firstEvent?.time ?: existing.lastEventTime,
                    lastUpdated = now,
                    eventsJson = eventsJson,
                    estimatedDeliveryTime = tracking.estimatedDeliveryTime,
                    daysInTransit = tracking.daysInTransit,
                    originCountry = tracking.originCountry,
                    destCountry = tracking.destCountry,
                    progressRate = tracking.progressRate,
                    destCarrierName = tracking.destCarrier?.name ?: existing.destCarrierName,
                    destCarrierPhone = tracking.destCarrier?.phone ?: existing.destCarrierPhone,
                    destCarrierUrl = tracking.destCarrier?.url ?: existing.destCarrierUrl,
                    destCarrierEmail = tracking.destCarrier?.email ?: existing.destCarrierEmail,
                    rawApiJson = tracking.rawApiJson ?: existing.rawApiJson,
                    isReceived = existing.isReceived || nowDelivered,
                    receivedAt = if (!existing.isReceived && nowDelivered) now else existing.receivedAt
                )
                dao.update(updated)
                existing.id to statusChanged
            }
        }
    }

    // ─── Mappers ─────────────────────────────────────────────────────────────

    private fun PackageEntity.toDomain(): TrackedPackage {
        val eventsType = object : TypeToken<List<TrackingEvent>>() {}.type
        val events: List<TrackingEvent> = try {
            gson.fromJson(eventsJson, eventsType) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val status = try {
            PackageStatus.valueOf(this.status)
        } catch (_: Exception) {
            PackageStatus.UNKNOWN
        }
        val itemPhotos: List<String> = try {
            itemPhotosJson
                ?.let { gson.fromJson<List<String>>(it, object : TypeToken<List<String>>() {}.type) }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val destCarrier = destCarrierName?.takeIf { it.isNotBlank() }?.let { name ->
            DestCarrierInfo(
                name = name,
                phone = destCarrierPhone,
                url = destCarrierUrl,
                email = destCarrierEmail
            )
        }
        return TrackedPackage(
            id = id,
            trackingNumber = trackingNumber,
            name = name,
            photoUri = photoUri,
            status = status,
            statusDescription = statusDescription,
            lastEvent = events.firstOrNull(),
            events = events,
            lastUpdated = lastUpdated,
            isReceived = isReceived,
            createdAt = createdAt,
            estimatedDeliveryTime = estimatedDeliveryTime,
            daysInTransit = daysInTransit,
            originCountry = originCountry,
            destCountry = destCountry,
            externalOrderId = externalOrderId,
            progressRate = progressRate,
            destCarrier = destCarrier,
            localTrackingNumber = localTrackingNumber,
            rawApiJson = rawApiJson,
            itemCount = itemCount.coerceAtLeast(1),
            itemPhotoUris = itemPhotos,
            receivedAt = receivedAt,
            priceAmount = priceAmount,
            priceCurrency = priceCurrency,
            storeName = storeName,
            aliUrl = aliUrl
        )
    }

    private fun TrackedPackage.toEntity(): PackageEntity = PackageEntity(
        id = id,
        trackingNumber = trackingNumber,
        name = name,
        photoUri = photoUri,
        status = status.name,
        statusDescription = statusDescription,
        lastEventDescription = lastEvent?.description.orEmpty(),
        lastEventTime = lastEvent?.time ?: 0L,
        lastUpdated = lastUpdated,
        isReceived = isReceived,
        createdAt = createdAt,
        eventsJson = gson.toJson(events),
        estimatedDeliveryTime = estimatedDeliveryTime,
        daysInTransit = daysInTransit,
        originCountry = originCountry,
        destCountry = destCountry,
        externalOrderId = externalOrderId,
        progressRate = progressRate,
        destCarrierName = destCarrier?.name,
        destCarrierPhone = destCarrier?.phone,
        destCarrierUrl = destCarrier?.url,
        destCarrierEmail = destCarrier?.email,
        localTrackingNumber = localTrackingNumber,
        rawApiJson = rawApiJson,
        itemCount = itemCount,
        itemPhotosJson = itemPhotoUris.takeIf { it.isNotEmpty() }?.let { gson.toJson(it) },
        receivedAt = receivedAt,
        priceAmount = priceAmount,
        priceCurrency = priceCurrency,
        storeName = storeName,
        aliUrl = aliUrl
    )
}
