package com.michlind.packagetracker.domain.usecase

import android.util.Log
import com.michlind.packagetracker.domain.cloudsync.AssistantTakeover
import com.michlind.packagetracker.domain.model.ALI_EDITED_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.AliImportMode
import com.michlind.packagetracker.domain.model.AliOrderImport
import com.michlind.packagetracker.domain.model.ImportResult
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.repository.PackageRepository
import com.michlind.packagetracker.util.RemoteImageDownloader
import javax.inject.Inject

private const val TAG = "AliImport"

// AliExpress card status mapping:
//   "Ready to ship"     -> not yet sent
//   "Awaiting delivery" -> in transit (falls through both checks)
//   "Completed"         -> received
private fun isNotYetShipped(statusText: String?): Boolean {
    val s = (statusText ?: "").lowercase()
    return Regex("ready\\s*to\\s*ship").containsMatchIn(s)
}

private fun isReceivedStatus(statusText: String?): Boolean =
    (statusText ?: "").lowercase().contains("complet")

// "Cancelled" / "Order closed": the order will never ship.
private fun isCancelledStatus(statusText: String?): Boolean {
    val s = (statusText ?: "").lowercase()
    return s.contains("cancel") || Regex("(^|[^a-z])closed([^a-z]|$)").containsMatchIn(s)
}

class ImportAliOrderUseCase @Inject constructor(
    private val repository: PackageRepository,
    private val imageDownloader: RemoteImageDownloader
) {
    /**
     * Downloads every item thumbnail of a multi-item order. Item 0 reuses
     * [firstLocal] (the already-downloaded main photo) when given, so the
     * first image is never fetched twice for a brand-new order. Items whose
     * download fails are skipped, so the result can be shorter than [urls].
     */
    private suspend fun downloadItemPhotos(
        orderId: String,
        urls: List<String>,
        firstLocal: String?
    ): List<String> = urls.mapIndexedNotNull { index, url ->
        if (index == 0 && firstLocal != null) firstLocal
        else imageDownloader.download(url, fileBaseName = "${orderId}_$index")
    }

    suspend operator fun invoke(
        order: AliOrderImport,
        mode: AliImportMode = AliImportMode.Quick
    ): ImportResult {
        val externalId = "ali:${order.orderId}"
        // A package the user edited keeps its order link under the "edited"
        // prefix; it is still this order, not a new one.
        val existing = repository.getByExternalOrderId(externalId)
            ?: repository.getByExternalOrderId("$ALI_EDITED_ORDER_PREFIX${order.orderId}")
        val tn = order.trackingNumber?.trim().orEmpty()
        val notYetShipped = isNotYetShipped(order.statusText)
        val received = isReceivedStatus(order.statusText)
        val cancelled = isCancelledStatus(order.statusText)

        // All item thumbnails on the order card. Older scripts only sent the
        // first one (imageUrl), so fall back to that.
        val imageUrls = order.imageUrls.orEmpty().filter { it.isNotBlank() }
            .ifEmpty { listOfNotNull(order.imageUrl?.takeIf { it.isNotBlank() }) }
        val itemCount = maxOf(order.itemCount, imageUrls.size, 1)

        Log.d(
            TAG,
            "import order=${order.orderId} name='${order.name.take(40)}' " +
                "tn='${tn.ifBlank { "<none>" }}' existing=${existing != null} " +
                "existingTn='${existing?.trackingNumber.orEmpty()}' " +
                "cardStatus='${order.statusText.orEmpty()}' " +
                "notYetShipped=$notYetShipped received=$received " +
                "items=$itemCount images=${imageUrls.size}"
        )

        return runCatching {
            // The user's assistant may have added this order (from a shop or
            // courier email) before the import saw it. Then that package
            // becomes the AliExpress one instead of a second one appearing.
            val fromAssistant = if (existing == null && !cancelled) {
                AssistantTakeover.find(order.orderId, tn, repository.getAssistantPackages())
            } else null

            when {
                // A cancelled order is not a package. Never add one; drop the
                // one we have if it never shipped and the user hasn't touched
                // it (a manual edit clears the `ali:` prefix, a received mark
                // keeps it).
                cancelled -> {
                    if (existing == null) {
                        Log.d(TAG, "  -> SKIPPED (cancelled on AliExpress)")
                        ImportResult.SKIPPED
                    } else if (isRemovableAsCancelled(existing)) {
                        removePackage(existing)
                        Log.d(TAG, "  -> REMOVED id=${existing.id} (cancelled on AliExpress)")
                        ImportResult.REMOVED
                    } else {
                        Log.d(TAG, "  -> SKIPPED (cancelled on AliExpress, but shipped or received)")
                        ImportResult.SKIPPED
                    }
                }

                fromAssistant != null -> {
                    // Only fetch a photo when the package has none of its own.
                    val localPhoto = if (fromAssistant.photoUri.isNullOrBlank()) {
                        order.imageUrl?.let { imageDownloader.download(it, fileBaseName = order.orderId) }
                    } else null
                    val itemPhotos = if (itemCount > 1) {
                        downloadItemPhotos(order.orderId, imageUrls, localPhoto)
                    } else emptyList()
                    val sibling = if (tn.isNotBlank()) {
                        repository.getPackagesByTrackingNumber(tn).firstOrNull { it.id != fromAssistant.id }
                    } else null
                    val parcelReceivedAt = if (received) null
                        else receivedParcelTime(tn, excludeId = fromAssistant.id)
                    // Read again: the downloads above can take seconds, and
                    // the user may have edited, received or deleted it since.
                    val current = repository.getPackageById(fromAssistant.id)?.takeIf { it.isFromAssistant }
                    if (current == null) {
                        Log.d(TAG, "  -> SKIPPED (assistant package changed during import)")
                        ImportResult.SKIPPED
                    } else {
                        val taken = AssistantTakeover.takeOver(
                            current,
                            AssistantTakeover.AliFacts(
                                order = order,
                                tracking = tn,
                                received = received,
                                notYetShipped = notYetShipped,
                                itemCount = itemCount,
                                photoUri = localPhoto,
                                itemPhotoUris = itemPhotos,
                                parcelReceivedAt = parcelReceivedAt,
                                sibling = sibling
                            ),
                            nowMs = System.currentTimeMillis()
                        )
                        repository.updatePackage(taken)
                        repository.assistantPackageBecameAliOrder(taken.id)
                        Log.d(TAG, "  -> TOOK OVER assistant package id=${taken.id} as ${taken.externalOrderId}")
                        ImportResult.UPGRADED
                    }
                }

                existing == null -> {
                    val localPhoto = order.imageUrl?.let {
                        imageDownloader.download(it, fileBaseName = order.orderId)
                    }
                    val itemPhotos = if (itemCount > 1) {
                        downloadItemPhotos(order.orderId, imageUrls, localPhoto)
                    } else emptyList()

                    // If a row with this tracking number already exists, this
                    // new order is joining an existing multi-group (multiple
                    // AliExpress orders shipping under one TN). Inherit the
                    // group's tracking events / delivery metadata so the new
                    // row renders the same shipping progress as its siblings
                    // — otherwise the AliExpress-completed and ready-to-ship
                    // paths skip the Cainiao refresh below and we'd ship an
                    // empty timeline. Doesn't matter which sibling we pick;
                    // they all share the same TN-derived data after a refresh.
                    val sibling = if (tn.isNotBlank()) {
                        repository.getFirstByTrackingNumber(tn)
                    } else null

                    // Same tracking number = same physical parcel. If the user
                    // already marked that parcel received, this order arrived
                    // with it; adding it as active would make the parcel
                    // reappear in the active list.
                    val parcelReceivedAt = if (received) null
                        else receivedParcelTime(tn, excludeId = null)

                    // ORDER_PLACED requires a tracking number — without one we'd
                    // have nothing to refresh against Cainiao. If the iframe scrape
                    // failed on a shipped order, park it as NOT_YET_SENT; the
                    // upgrade path below will promote it once a re-import succeeds.
                    val baseStatus = when {
                        received -> PackageStatus.DELIVERED
                        notYetShipped || tn.isBlank() -> PackageStatus.NOT_YET_SENT
                        else -> PackageStatus.ORDER_PLACED
                    }
                    // Trust AliExpress for the boundary states (received /
                    // not yet sent); for anything in between, defer to the
                    // sibling's carrier-derived status so the multi-group's
                    // StatusBadge stays consistent.
                    val status = if (sibling != null && !received && !notYetShipped) {
                        sibling.status
                    } else baseStatus

                    val pkg = TrackedPackage(
                        trackingNumber = tn,
                        name = order.name,
                        photoUri = localPhoto,
                        status = status,
                        statusDescription = sibling?.statusDescription
                            ?: order.statusText.orEmpty(),
                        lastEvent = sibling?.lastEvent,
                        events = sibling?.events ?: emptyList(),
                        lastUpdated = sibling?.lastUpdated ?: 0L,
                        isReceived = received || parcelReceivedAt != null,
                        receivedAt = parcelReceivedAt ?: 0L,
                        createdAt = order.orderCreatedAt,
                        estimatedDeliveryTime = sibling?.estimatedDeliveryTime,
                        daysInTransit = sibling?.daysInTransit,
                        originCountry = sibling?.originCountry,
                        destCountry = sibling?.destCountry,
                        externalOrderId = externalId,
                        progressRate = sibling?.progressRate,
                        itemCount = itemCount,
                        itemPhotoUris = itemPhotos,
                        priceAmount = order.priceAmount?.takeIf { it > 0.0 },
                        priceCurrency = order.priceCurrency?.takeIf { it.isNotBlank() },
                        storeName = order.storeName?.takeIf { it.isNotBlank() },
                        // Only a single-product order links to its item page; a
                        // multi-item order links to the order page (see aliLink).
                        aliUrl = order.itemUrl?.takeIf { it.isNotBlank() && itemCount <= 1 }
                    )
                    val newId = repository.addPackage(pkg)
                    // Carrier-status fetch is no longer triggered inline.
                    // The caller is expected to follow this import with a
                    // syncStatus pass (every reachable flow does:
                    // quickFetchThenSyncStatus / fullFetchThenSyncStatus),
                    // and that pass refreshes every eligible TN — including
                    // this brand-new one — exactly once.
                    Log.d(
                        TAG,
                        "  -> ADDED id=$newId status=$status received=$received " +
                            "sibling=${sibling != null}"
                    )
                    ImportResult.ADDED
                }

                // Existing record — apply any upgrades AliExpress now offers:
                //  - mark received if the order completed on the website
                //  - fill in tracking number if the iframe scrape succeeded this time
                //  - backfill name / image if a previous import didn't capture them
                else -> {
                    var updated: TrackedPackage = existing
                    val reasons = mutableListOf<String>()

                    if (received && !existing.isReceived) {
                        updated = updated.copy(
                            isReceived = true,
                            status = PackageStatus.DELIVERED,
                            statusDescription = order.statusText.orEmpty(),
                            receivedAt = System.currentTimeMillis()
                        )
                        reasons += "received"
                    }

                    // Tracking-number write rules:
                    //  - Quick mode: only ever fill in a blank one (current
                    //    behavior — never trample an existing value).
                    //  - Full Sync mode: also overwrite a non-blank TN if
                    //    AliExpress now reports a different value, but only
                    //    for orders that still carry an `ali:`-prefixed
                    //    externalOrderId. Typing a tracking number by hand
                    //    swaps that prefix in AddEditViewModel.save(), so
                    //    this path never touches anything the user typed.
                    val isAliOwned = (existing.externalOrderId ?: "")
                        .startsWith("ali:")
                    val incomingDiffers = tn.isNotBlank() &&
                        tn != existing.trackingNumber
                    val wasBlank = existing.trackingNumber.isBlank()
                    val shouldUpdateTn = incomingDiffers && (
                        wasBlank ||
                        (mode == AliImportMode.FullSync && isAliOwned)
                    )
                    val tnChanged = shouldUpdateTn && !wasBlank
                    if (shouldUpdateTn) {
                        updated = updated.copy(
                            trackingNumber = tn,
                            // don't downgrade DELIVERED above
                            status = if (updated.status == PackageStatus.DELIVERED) updated.status
                                     else PackageStatus.ORDER_PLACED,
                            // Existing events belong to the old TN — wipe
                            // them when the TN changes so the follow-up
                            // refreshPackage() repopulates with the new
                            // carrier history. Blank → non-blank: nothing
                            // to wipe (events were already empty).
                            lastEvent = if (tnChanged) null else updated.lastEvent,
                            events = if (tnChanged) emptyList() else updated.events
                        )
                        reasons += if (wasBlank) "got tn" else "tn changed"
                    }
                    // The number this order just got may belong to a parcel
                    // the user already marked received (another order in the
                    // same shipment). Then this order arrived with it.
                    if (shouldUpdateTn && !updated.isReceived) {
                        receivedParcelTime(tn, excludeId = existing.id)?.let { at ->
                            // Received packages are not looked up, so take the
                            // parcel's history from the order that has it.
                            val parcel = repository.getPackagesByTrackingNumber(tn)
                                .filter { it.id != existing.id }
                                .maxByOrNull { it.events.size }
                            updated = updated.copy(
                                isReceived = true,
                                receivedAt = at,
                                lastEvent = parcel?.lastEvent ?: updated.lastEvent,
                                events = parcel?.events ?: updated.events,
                                daysInTransit = parcel?.daysInTransit ?: updated.daysInTransit
                            )
                            reasons += "parcel already received"
                        }
                    }
                    if (existing.name.isBlank() && order.name.isNotBlank()) {
                        updated = updated.copy(name = order.name)
                        reasons += "name"
                    }

                    if (existing.photoUri.isNullOrBlank() && !order.imageUrl.isNullOrBlank()) {
                        val photo = imageDownloader.download(order.imageUrl, fileBaseName = order.orderId)
                        if (!photo.isNullOrBlank()) {
                            updated = updated.copy(photoUri = photo)
                            reasons += "photo"
                        }
                    }

                    // Orders imported while the date scrape was broken have
                    // createdAt = 0, which drops them from the delivery-time
                    // statistics. Fill it in as soon as the card gives us one.
                    if (existing.createdAt <= 0L && order.orderCreatedAt > 0L) {
                        updated = updated.copy(createdAt = order.orderCreatedAt)
                        reasons += "date"
                    }

                    // Price and store come off the card; fill them in for orders
                    // imported before they were captured. Never overwrite: a
                    // price the user typed by hand must win.
                    val incomingPrice = order.priceAmount?.takeIf { it > 0.0 }
                    if (existing.priceAmount == null && incomingPrice != null) {
                        updated = updated.copy(
                            priceAmount = incomingPrice,
                            priceCurrency = order.priceCurrency?.takeIf { it.isNotBlank() }
                        )
                        reasons += "price"
                    }
                    if (existing.storeName.isNullOrBlank() && !order.storeName.isNullOrBlank()) {
                        updated = updated.copy(storeName = order.storeName)
                        reasons += "store"
                    }
                    val incomingLink = order.itemUrl?.takeIf { it.isNotBlank() && itemCount <= 1 }
                    if (existing.aliUrl.isNullOrBlank() && incomingLink != null) {
                        updated = updated.copy(aliUrl = incomingLink)
                        reasons += "link"
                    }

                    // Orders imported before multi-item support (or whose card
                    // showed fewer items back then) only have the first photo.
                    // Re-download the full gallery whenever the card now shows
                    // more items than we have photos for.
                    val needsItemBackfill = itemCount > 1 && imageUrls.size > 1 &&
                        (existing.itemCount != itemCount ||
                            existing.itemPhotoUris.size < imageUrls.size)
                    if (needsItemBackfill) {
                        val itemPhotos = downloadItemPhotos(order.orderId, imageUrls, firstLocal = null)
                        if (itemPhotos.size > existing.itemPhotoUris.size ||
                            existing.itemCount != itemCount
                        ) {
                            updated = updated.copy(
                                itemCount = itemCount,
                                itemPhotoUris = itemPhotos
                            )
                            reasons += "items"
                        }
                    }

                    // An assistant-added package on this order's tracking
                    // number is the same parcel (the assistant added it
                    // before this order had its number). Join it into this
                    // one, so the parcel does not show as two orders.
                    val twin = AssistantTakeover.findForMerge(updated, repository.getAssistantPackages())
                    if (twin != null) {
                        updated = AssistantTakeover.merge(updated, twin)
                        reasons += "joined assistant package ${twin.id}"
                    }

                    if (reasons.isEmpty()) {
                        Log.d(TAG, "  -> SKIPPED (already imported, no change)")
                        ImportResult.SKIPPED
                    } else {
                        // `existing` was read before the photo downloads
                        // above, which can take seconds. Don't write a stale
                        // "not received" over a mark the user made meanwhile.
                        if (!updated.isReceived) {
                            repository.getPackageById(existing.id)
                                ?.takeIf { it.isReceived }
                                ?.let { now ->
                                    updated = updated.copy(
                                        isReceived = true,
                                        receivedAt = now.receivedAt
                                    )
                                }
                        }
                        repository.updatePackage(updated)
                        if (twin != null) {
                            repository.assistantPackageBecameAliOrder(existing.id, absorbedId = twin.id)
                        }
                        // No inline carrier refresh on TN changes either —
                        // the trailing syncStatus picks them up. (This used
                        // to also handle wiping the timeline before the
                        // refresh; the wipe still happens above where
                        // updated.events is set to emptyList on tnChanged.)
                        Log.d(TAG, "  -> UPGRADED id=${existing.id} (${reasons.joinToString()})")
                        ImportResult.UPGRADED
                    }
                }
            }
        }.getOrElse {
            Log.e(TAG, "  -> FAILED order=${order.orderId}", it)
            ImportResult.FAILED
        }
    }

    /**
     * Deletes AliExpress "To Ship" packages whose order no longer appears in
     * the import listing. An order cancelled before shipping leaves every
     * tab we scrape, so the import never sees it again and its package would
     * otherwise sit in To Ship forever.
     *
     * Only runs when [processingFullyListed] — the Processing tab was expanded
     * to its last page — so a budget-capped or skipped tab can't make a live
     * order look missing. A shipped order shows up in Processed and is in
     * [seenOrderIds]; one that shipped past the Processed budget is the one
     * known gap, so this deliberately requires a blank tracking number too.
     *
     * @return the ids of the deleted packages.
     */
    suspend fun removeVanishedNotYetSent(
        seenOrderIds: Set<String>,
        processingFullyListed: Boolean
    ): List<Long> {
        if (!processingFullyListed) {
            Log.d(TAG, "vanished check skipped: Processing tab not fully listed")
            return emptyList()
        }
        val candidates = runCatching { repository.getAliNotYetSentPackages() }
            .getOrDefault(emptyList())
        val vanished = candidates.filter { pkg ->
            val orderId = pkg.externalOrderId.orEmpty().removePrefix("ali:")
            orderId.isNotBlank() && orderId !in seenOrderIds && isRemovableAsCancelled(pkg)
        }
        Log.d(
            TAG,
            "vanished check: toShip=${candidates.size} listed=${seenOrderIds.size} " +
                "vanished=${vanished.size}"
        )
        return vanished.mapNotNull { pkg ->
            runCatching { removePackage(pkg) }
                .onSuccess { Log.d(TAG, "  -> REMOVED id=${pkg.id} order=${pkg.externalOrderId} (vanished)") }
                .onFailure { Log.e(TAG, "  -> failed to remove id=${pkg.id}", it) }
                .map { pkg.id }
                .getOrNull()
        }
    }

    /**
     * When every package already on [tn] is marked received, the time that
     * parcel was received; otherwise null. Always null for a blank number,
     * which identifies no parcel.
     */
    private suspend fun receivedParcelTime(tn: String, excludeId: Long?): Long? {
        if (tn.isBlank()) return null
        val others = repository.getPackagesByTrackingNumber(tn).filter { it.id != excludeId }
        if (others.isEmpty() || others.any { !it.isReceived }) return null
        return others.maxOf { it.receivedAt }
    }

    private fun isRemovableAsCancelled(pkg: TrackedPackage): Boolean =
        pkg.externalOrderId.orEmpty().startsWith("ali:") &&
            pkg.status == PackageStatus.NOT_YET_SENT &&
            pkg.trackingNumber.isBlank() &&
            !pkg.isReceived

    private suspend fun removePackage(pkg: TrackedPackage) {
        repository.deletePackage(pkg.id)
        pkg.allPhotoUris.forEach { uri -> runCatching { imageDownloader.delete(uri) } }
    }
}
