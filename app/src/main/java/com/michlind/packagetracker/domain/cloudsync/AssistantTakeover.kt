package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.ALI_EDITED_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.ALI_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.AliOrderImport
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage

/**
 * An AliExpress order the assistant added before the AliExpress import saw
 * it must not show up twice. When the import meets such an order it does not
 * create a second package: the assistant's package becomes the AliExpress
 * one ("takeover", same row, same id) or, when the AliExpress package is
 * already there, the two are joined ("merge").
 *
 * Pure Kotlin, so every decision is unit tested. A match is only ever an
 * exact order id or an exact tracking number, and only when it points at one
 * package. Never a name, a store or a date.
 */
object AssistantTakeover {

    /** Marks the "add" entry of a package that has since become an AliExpress order: no Undo. */
    const val REASON_TAKEN_OVER = "taken_over"

    /** Tracking numbers compare without spaces and without case. */
    fun normalise(number: String?): String =
        number.orEmpty().filterNot { it.isWhitespace() }.uppercase()

    private fun carries(pkg: TrackedPackage, number: String): Boolean =
        number.isNotEmpty() &&
            (normalise(pkg.trackingNumber) == number || normalise(pkg.localTrackingNumber) == number)

    /**
     * The assistant-added package that is the AliExpress order [orderId]
     * (whose tracking number is [tracking], blank if it has none yet), or
     * null when there is none or it is not clear which one.
     *
     * 1. The order id the assistant stored is exactly this order's id. With
     *    several such packages (one order sent as several parcels) only the
     *    one that carries this tracking number is it.
     * 2. Otherwise a package with no order id that carries exactly this
     *    tracking number, as its tracking or its local tracking number. A
     *    package that names a different order id is that other order's.
     *
     * Received packages take part too: they stay received.
     */
    fun find(orderId: String, tracking: String?, packages: List<TrackedPackage>): TrackedPackage? {
        val candidates = packages.filter { it.isFromAssistant }
        val id = orderId.trim()
        val number = normalise(tracking)
        val byOrder = if (id.isEmpty()) emptyList() else candidates.filter { it.orderNumber?.trim() == id }
        return when {
            byOrder.size == 1 -> byOrder.single()
            byOrder.size > 1 -> byOrder.singleOrNull { carries(it, number) }
            else -> candidates.singleOrNull { it.orderNumber.isNullOrBlank() && carries(it, number) }
        }
    }

    /** What the import knows about the order, with its downloads already done. */
    data class AliFacts(
        val order: AliOrderImport,
        /** The order's tracking number on AliExpress, trimmed; blank if none yet. */
        val tracking: String,
        /** AliExpress shows the order as completed. */
        val received: Boolean,
        /** AliExpress shows the order as not shipped yet. */
        val notYetShipped: Boolean,
        val itemCount: Int,
        /** Downloaded main photo, if the package has none of its own. */
        val photoUri: String?,
        val itemPhotoUris: List<String>,
        /** When the parcel with this tracking number was marked received by the user, if it was. */
        val parcelReceivedAt: Long?,
        /** Another package already on this tracking number, to share its carrier history. */
        val sibling: TrackedPackage?
    )

    /**
     * [assistantPkg] turned into the AliExpress package of the order: same
     * id, AliExpress data filled in, and what is already on the package kept.
     *
     * The app does not record who set a value, the user or the assistant, so
     * every value that is already there is kept: name, photo, tracking number,
     * local tracking number, courier, store, price and received state. If the
     * package has a tracking number other than the one AliExpress shows, it
     * is linked as "edited", so Full Sync never overwrites it.
     */
    fun takeOver(assistantPkg: TrackedPackage, facts: AliFacts, nowMs: Long): TrackedPackage {
        val order = facts.order
        val own = assistantPkg.trackingNumber.trim()
        val sameNumber = own.isEmpty() || normalise(own) == normalise(facts.tracking)
        val tracking = if (sameNumber) facts.tracking else own
        val gotNumber = own.isEmpty() && tracking.isNotEmpty()
        val prefix = if (sameNumber) ALI_ORDER_PREFIX else ALI_EDITED_ORDER_PREFIX

        // A package that just got its number can share the carrier history of
        // the parcel it travels in. Only when it has none of its own.
        val sibling = facts.sibling?.takeIf {
            gotNumber && assistantPkg.events.isEmpty() && it.id != assistantPkg.id && it.events.isNotEmpty()
        }
        val parcelReceivedAt = facts.parcelReceivedAt?.takeIf { normalise(tracking) == normalise(facts.tracking) }
        val isReceived = assistantPkg.isReceived || facts.received || parcelReceivedAt != null
        val receivedAt = when {
            assistantPkg.isReceived -> assistantPkg.receivedAt
            facts.received -> nowMs
            else -> parcelReceivedAt ?: 0L
        }
        val waiting = facts.notYetShipped && tracking.isEmpty() && assistantPkg.events.isEmpty() && !isReceived
        val status = when {
            facts.received -> PackageStatus.DELIVERED
            // AliExpress knows best whether its own order has left.
            waiting -> PackageStatus.NOT_YET_SENT
            sibling != null -> sibling.status
            else -> assistantPkg.status
        }
        val events = sibling?.events ?: assistantPkg.events
        return assistantPkg.copy(
            trackingNumber = tracking,
            name = assistantPkg.name.ifBlank { order.name },
            photoUri = assistantPkg.photoUri?.takeIf { it.isNotBlank() } ?: facts.photoUri,
            status = status,
            statusDescription = when {
                facts.received || waiting -> order.statusText.orEmpty()
                sibling != null -> sibling.statusDescription
                else -> assistantPkg.statusDescription
            },
            events = events,
            lastEvent = (events + assistantPkg.assistantEvents).maxByOrNull { it.time },
            // A number that was never looked up is looked up on the next refresh.
            lastUpdated = sibling?.lastUpdated ?: if (gotNumber) 0L else assistantPkg.lastUpdated,
            isReceived = isReceived,
            receivedAt = receivedAt,
            createdAt = order.orderCreatedAt.takeIf { it > 0L } ?: assistantPkg.createdAt,
            estimatedDeliveryTime = assistantPkg.estimatedDeliveryTime ?: sibling?.estimatedDeliveryTime,
            daysInTransit = sibling?.daysInTransit ?: assistantPkg.daysInTransit,
            originCountry = sibling?.originCountry ?: assistantPkg.originCountry,
            destCountry = sibling?.destCountry ?: assistantPkg.destCountry,
            progressRate = sibling?.progressRate ?: assistantPkg.progressRate,
            externalOrderId = prefix + order.orderId,
            itemCount = facts.itemCount,
            itemPhotoUris = facts.itemPhotoUris,
            priceAmount = assistantPkg.priceAmount ?: order.priceAmount?.takeIf { it > 0.0 },
            priceCurrency = if (assistantPkg.priceAmount != null) assistantPkg.priceCurrency
            else order.priceCurrency?.takeIf { it.isNotBlank() },
            storeName = assistantPkg.storeName?.takeIf { it.isNotBlank() } ?: order.storeName?.takeIf { it.isNotBlank() },
            aliUrl = order.itemUrl?.takeIf { it.isNotBlank() && facts.itemCount <= 1 },
            orderNumber = order.orderId
        )
    }

    /**
     * The assistant-added package that is the same parcel as the AliExpress
     * package [aliPkg], which already exists: no order id of its own (or this
     * order's) and exactly [aliPkg]'s tracking number. Null when there is
     * none, or more than one.
     */
    fun findForMerge(aliPkg: TrackedPackage, packages: List<TrackedPackage>): TrackedPackage? {
        val number = normalise(aliPkg.trackingNumber)
        if (number.isEmpty()) return null
        val orderId = aliPkg.externalOrderId.orEmpty().substringAfter(':')
        return packages.singleOrNull {
            it.isFromAssistant && it.id != aliPkg.id && carries(it, number) &&
                (it.orderNumber.isNullOrBlank() || it.orderNumber.trim() == orderId)
        }
    }

    /**
     * [aliPkg] with what only [assistantPkg] knows added to it; the caller
     * then deletes [assistantPkg]. The AliExpress package keeps everything it
     * already has. It takes the assistant's reports, and the local tracking
     * number, courier, delivery date and photo where it has none. A parcel
     * the user marked received stays received.
     */
    fun merge(aliPkg: TrackedPackage, assistantPkg: TrackedPackage): TrackedPackage {
        val reports = (aliPkg.assistantEvents + assistantPkg.assistantEvents)
            .distinct().sortedByDescending { it.time }
        val isReceived = aliPkg.isReceived || assistantPkg.isReceived
        // With no carrier history on either, the assistant's status is the best there is.
        val useAssistantStatus = !aliPkg.isReceived && aliPkg.events.isEmpty() &&
            assistantPkg.assistantEvents.isNotEmpty() && aliPkg.status != PackageStatus.DELIVERED
        return aliPkg.copy(
            assistantEvents = reports,
            lastEvent = (aliPkg.events + reports).maxByOrNull { it.time } ?: aliPkg.lastEvent,
            status = if (useAssistantStatus) assistantPkg.status else aliPkg.status,
            statusDescription = if (useAssistantStatus) assistantPkg.statusDescription else aliPkg.statusDescription,
            localTrackingNumber = aliPkg.localTrackingNumber?.takeIf { it.isNotBlank() }
                ?: assistantPkg.localTrackingNumber,
            destCarrier = aliPkg.destCarrier ?: assistantPkg.destCarrier,
            estimatedDeliveryTime = aliPkg.estimatedDeliveryTime ?: assistantPkg.estimatedDeliveryTime,
            photoUri = aliPkg.photoUri?.takeIf { it.isNotBlank() } ?: assistantPkg.photoUri,
            isReceived = isReceived,
            receivedAt = when {
                aliPkg.isReceived -> aliPkg.receivedAt
                assistantPkg.isReceived -> assistantPkg.receivedAt
                else -> 0L
            },
            orderNumber = aliPkg.orderNumber ?: assistantPkg.orderNumber
        )
    }
}
