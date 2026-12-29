package com.michlind.packagetracker.data.repository

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.michlind.packagetracker.BuildConfig
import com.michlind.packagetracker.data.api.CainiaoApiService
import com.michlind.packagetracker.data.api.CainiaoPackageData
import com.michlind.packagetracker.data.api.CainiaoResponse
import com.michlind.packagetracker.data.api.MockCainiaoResponseGenerator
import com.michlind.packagetracker.data.db.PackageDao
import com.michlind.packagetracker.data.db.PackageEntity
import com.michlind.packagetracker.data.db.TrackingSmsDao
import com.michlind.packagetracker.data.preferences.MockTrackingPreferenceRepository
import com.michlind.packagetracker.data.db.AssistantDao
import com.michlind.packagetracker.domain.cloudsync.AssistantPackages
import com.michlind.packagetracker.domain.cloudsync.AssistantTakeover
import com.michlind.packagetracker.domain.cloudsync.PackageChangeNotifier
import com.michlind.packagetracker.domain.model.DestCarrierInfo
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import com.michlind.packagetracker.domain.model.TrackingResult
import com.michlind.packagetracker.domain.repository.PackageRepository
import com.michlind.packagetracker.util.PickupSms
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
    private val smsDao: TrackingSmsDao,
    private val api: CainiaoApiService,
    private val gson: Gson,
    private val mockPrefs: MockTrackingPreferenceRepository,
    // Bumped after every write so Cloud sync knows a fresh snapshot is due.
    private val changes: PackageChangeNotifier,
    private val assistantDao: AssistantDao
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

    override suspend fun getPackagesForSnapshot(receivedSince: Long): List<TrackedPackage> =
        dao.getPackagesForSnapshot(receivedSince).map { it.toDomain() }

    override suspend fun getAllPackages(): List<TrackedPackage> =
        dao.getAll().map { it.toDomain() }

    override suspend fun getPackagesEligibleForRefresh(): List<TrackedPackage> =
        dao.getPackagesEligibleForRefresh().map { it.toDomain() }

    override suspend fun addPackage(pkg: TrackedPackage): Long {
        val entity = pkg.toEntity()
        return dao.insert(entity).also { changes.notifyChanged() }
    }

    override suspend fun updatePackage(pkg: TrackedPackage) {
        dao.update(pkg.toEntity())
        changes.notifyChanged()
    }

    override suspend fun deletePackage(id: Long) {
        dao.deleteById(id)
        cache.remove(id)
        changes.notifyChanged()
    }

    override suspend fun setAssistantPhoto(id: Long, uri: String): Boolean =
        (dao.setAssistantPhoto(id, uri) > 0).also { changed ->
            if (changed) {
                cache.remove(id)
                changes.notifyChanged()
            }
        }

    override suspend fun restoreAssistantPhoto(id: Long, current: String, previous: String?): Boolean =
        (dao.restoreAssistantPhoto(id, current, previous) > 0).also { changed ->
            if (changed) {
                cache.remove(id)
                changes.notifyChanged()
            }
        }

    override suspend fun markAsReceived(id: Long, isReceived: Boolean) {
        dao.setReceived(id, isReceived, System.currentTimeMillis())
        changes.notifyChanged()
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
        changes.notifyChanged()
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
            Result.success(response.module[0].toTrackingResult())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun CainiaoPackageData.toTrackingResult(): TrackingResult {
        val data = this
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
        // covers every field the UI actually depends on. Wrapped as a
        // one-entry response so a batched lookup stores the same shape
        // as a single one.
        val rawApiJson = runCatching {
            gson.toJson(CainiaoResponse(module = listOf(data), success = true))
        }.getOrNull()

        return TrackingResult(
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
    }

    override suspend fun refreshPackage(id: Long): Result<Boolean> {
        val existing = dao.getById(id) ?: return Result.failure(Exception("Package not found"))
        val trackingNumber = existing.trackingNumber
        if (trackingNumber.isBlank()) return Result.failure(Exception("No tracking number yet"))
        return trackPackage(trackingNumber).map { tracking ->
            applyTracking(trackingNumber, tracking, requestedId = id)[id] ?: false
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

    override suspend fun getAssistantPackages(): List<TrackedPackage> =
        dao.getAssistantPackages().map { it.toDomain() }

    override suspend fun assistantPackageBecameAliOrder(packageId: Long, absorbedId: Long?) {
        if (absorbedId != null && absorbedId != packageId) {
            assistantDao.repointActivity(fromId = absorbedId, toId = packageId)
            assistantDao.repointSourceKeys(fromId = absorbedId, toId = packageId)
            dao.deleteById(absorbedId)
            cache.remove(absorbedId)
        }
        assistantDao.markAddsTakenOver(packageId, AssistantTakeover.REASON_TAKEN_OVER)
        changes.notifyChanged()
    }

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
            applyTracking(trackingNumber, tracking)
        }
    }

    override suspend fun refreshTrackingNumbers(
        trackingNumbers: List<String>
    ): Result<Map<Long, Boolean>> {
        // Blank means "not shipped yet": never ask Cainiao about it (see
        // refreshTrackingNumber).
        var remaining = trackingNumbers.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val changes = mutableMapOf<Long, Boolean>()
        return try {
            // Normally one pass: everything goes out in a single request and
            // every number comes back. The loop only repeats for numbers the
            // response left out, in case Cainiao caps how many it answers at
            // once, and stops as soon as a pass answers none of them.
            while (remaining.isNotEmpty()) {
                val answered = fetchBatch(remaining)
                for ((tn, data) in answered) {
                    changes += applyTracking(tn, data.toTrackingResult())
                }
                if (answered.isEmpty()) break
                remaining = remaining - answered.keys
                if (remaining.isNotEmpty()) delay(BATCH_FOLLOW_UP_GAP_MS)
            }
            Result.success(changes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** One request for all of [tns]; returns the entries keyed by the requested number. */
    private suspend fun fetchBatch(tns: List<String>): Map<String, CainiaoPackageData> {
        if (BuildConfig.DEBUG && mockPrefs.enabled.value) {
            delay(1500)
            return tns.mapNotNull { tn ->
                MockCainiaoResponseGenerator.generate(tn).module?.firstOrNull()?.let { tn to it }
            }.toMap()
        }
        val module = api.trackPackage(tns.joinToString(",")).module.orEmpty()
        val requested = tns.associateBy { it.uppercase() }
        val byNumber = mutableMapOf<String, CainiaoPackageData>()
        module.forEach { data ->
            requested[data.mailNo?.trim()?.uppercase()]?.let { byNumber[it] = data }
        }
        // Cainiao can echo a number back in another form (or not at all). When
        // it answered for every number we sent, pair such an entry with the
        // number in the same position instead of dropping it. This also keeps
        // a lone lookup trusting its only entry, as it always has.
        if (module.size == tns.size) {
            module.forEachIndexed { i, data ->
                val echoed = data.mailNo?.trim()?.uppercase()
                if (echoed !in requested && tns[i] !in byNumber) byNumber[tns[i]] = data
            }
        }
        return byNumber
    }

    /**
     * Writes [tracking] to the rows under [trackingNumber]; id → status changed.
     * Received packages no longer update, so they are skipped even when an
     * order that shares their number is still on its way. The exception is
     * [requestedId], a package that was asked about by itself.
     */
    private suspend fun applyTracking(
        trackingNumber: String,
        tracking: TrackingResult,
        requestedId: Long? = null
    ): Map<Long, Boolean> {
        // Read the rows AFTER the network call. The call takes seconds, and
        // writing back a copy read before it would silently undo anything
        // the user did meanwhile (mark received, rename, attach a photo).
        val existingRows = dao.getByTrackingNumber(trackingNumber)
            .filter { !it.isReceived || it.id == requestedId }
        val now = System.currentTimeMillis()
        val eventsJson = gson.toJson(tracking.events)
        val firstEvent = tracking.events.firstOrNull()
        return existingRows.associate { existing ->
            // Cainiao answered but knows nothing about this parcel, and the
            // user's assistant has reported on it: keep what the assistant
            // said. Only the time moves, so it is not asked again right away.
            if (AssistantPackages.keepAssistantState(
                    hasAssistantReports = !existing.assistantEventsJson.isNullOrBlank(),
                    carrierEventCount = tracking.events.size
                )
            ) {
                dao.update(existing.copy(lastUpdated = now))
                return@associate existing.id to false
            }
            // Cainiao never hears about the pickup scan for some parcels; the
            // courier's SMS, if we have one cached, fills that in.
            val carrierStatus = PickupSms.resolve(
                status = tracking.status,
                latestEventTime = firstEvent?.time ?: 0L,
                messages = smsFor(existing)
            )
            // The user's assistant may know something newer than the carrier
            // (the local courier's "waiting at the pickup point" while the
            // carrier still shows customs). Computed again on every refresh
            // from the same inputs, so a refresh without new carrier events
            // changes nothing and notifies nobody.
            val status = AssistantPackages.shownStatus(
                carrierStatus = carrierStatus,
                carrierLatestMs = tracking.events.maxOfOrNull { it.time } ?: 0L,
                assistantEvents = assistantEventsOf(existing)
            )
            val statusChanged = existing.status != status.name
            // Once Cainiao reports DELIVERED, automatically promote the
            // package to "received" so it leaves the active list — saves
            // the user from manually flipping the toggle on every parcel.
            // Only the carrier's own word counts: "delivered" from the
            // assistant never marks a package as received.
            val nowDelivered = carrierStatus == PackageStatus.DELIVERED
            val updated = existing.copy(
                status = status.name,
                carrierStatus = carrierStatus.name,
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
        }.also { changes.notifyChanged() }
    }

    private fun assistantEventsOf(entity: PackageEntity): List<TrackingEvent> = try {
        entity.assistantEventsJson
            ?.let { gson.fromJson<List<TrackingEvent>>(it, object : TypeToken<List<TrackingEvent>>() {}.type) }
            ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    /** Cached SMS mentioning this package's tracking number or its local-courier one. */
    private suspend fun smsFor(pkg: PackageEntity): List<PickupSms.Message> {
        val numbers = listOfNotNull(
            pkg.trackingNumber.takeIf { it.isNotBlank() },
            pkg.localTrackingNumber?.takeIf { it.isNotBlank() }
        )
        if (numbers.isEmpty()) return emptyList()
        return runCatching { smsDao.getForTrackingNumbers(numbers) }
            .getOrDefault(emptyList())
            .map { PickupSms.Message(it.body, it.timestamp) }
    }

    override suspend fun applySmsPickupStatus(): Set<Long> {
        val changed = mutableSetOf<Long>()
        for (pkg in dao.getPackagesEligibleForRefresh()) {
            val current = runCatching { PackageStatus.valueOf(pkg.status) }.getOrNull() ?: continue
            val resolved = PickupSms.resolve(current, pkg.lastEventTime, smsFor(pkg))
            if (resolved == current) continue
            // Re-read before writing: only the status moves, and the row may
            // have changed since the list was loaded.
            val fresh = dao.getById(pkg.id) ?: continue
            if (fresh.status != pkg.status || fresh.isReceived) continue
            dao.update(fresh.copy(status = resolved.name))
            cache[pkg.id]?.let { cache[pkg.id] = it.copy(status = resolved) }
            changed += pkg.id
        }
        if (changed.isNotEmpty()) changes.notifyChanged()
        return changed
    }

    private companion object {
        // Pause before re-asking for numbers a batched response left out.
        const val BATCH_FOLLOW_UP_GAP_MS = 750L
    }

    // ─── Mappers ─────────────────────────────────────────────────────────────

    private fun PackageEntity.toDomain(): TrackedPackage {
        val eventsType = object : TypeToken<List<TrackingEvent>>() {}.type
        val events: List<TrackingEvent> = try {
            gson.fromJson(eventsJson, eventsType) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val assistantEvents: List<TrackingEvent> = try {
            assistantEventsJson?.let { gson.fromJson<List<TrackingEvent>>(it, eventsType) } ?: emptyList()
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
            lastEvent = (events + assistantEvents).maxByOrNull { it.time } ?: events.firstOrNull(),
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
            aliUrl = aliUrl,
            assistantEvents = assistantEvents,
            orderNumber = orderNumber,
            carrierStatus = carrierStatus?.let { name -> PackageStatus.entries.firstOrNull { it.name == name } },
            assistantPhotoUri = assistantPhotoUri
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
        aliUrl = aliUrl,
        assistantEventsJson = assistantEvents.takeIf { it.isNotEmpty() }?.let { gson.toJson(it) },
        orderNumber = orderNumber,
        carrierStatus = carrierStatus?.name,
        assistantPhotoUri = assistantPhotoUri
    )
}
