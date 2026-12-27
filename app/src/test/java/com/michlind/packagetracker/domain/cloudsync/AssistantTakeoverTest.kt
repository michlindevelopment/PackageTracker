package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.data.cloudsync.AssistantActivity
import com.michlind.packagetracker.domain.model.AliOrderImport
import com.michlind.packagetracker.domain.model.DestCarrierInfo
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** An AliExpress order the assistant added first must not appear twice. */
class AssistantTakeoverTest {

    private val now = 1_800_000_000_000L
    private val orderId = "8200000001"

    private fun assistantPkg(
        id: Long,
        sourceKey: String = "aliexpress:$id",
        orderNumber: String? = null,
        tracking: String = "",
        local: String? = null,
        name: String = "Headphones (from email)",
        isReceived: Boolean = false
    ) = AssistantPackages.newPackage(
        AddPackageRequest(
            name = name, sourceKey = sourceKey, tracking = tracking.ifEmpty { null }, localTracking = local,
            orderId = orderNumber, store = "Email Store", courier = "Example Post",
            status = PackageStatus.SHIPPED, eventText = "Shipped, says the email", eventAtMs = now - 5000
        ),
        nowMs = now - 4000,
        zone = ZoneOffset.UTC
    ).copy(id = id, isReceived = isReceived, receivedAt = if (isReceived) now - 100 else 0L)

    private fun plainPkg(id: Long, tracking: String, externalOrderId: String? = null, isReceived: Boolean = false) =
        TrackedPackage(
            id = id, trackingNumber = tracking, name = "Other $id", photoUri = null,
            status = PackageStatus.IN_TRANSIT, statusDescription = "On the way", lastEvent = null,
            events = emptyList(), lastUpdated = 9_000L, isReceived = isReceived, createdAt = 0L,
            estimatedDeliveryTime = null, daysInTransit = null, originCountry = null, destCountry = null,
            externalOrderId = externalOrderId
        )

    private fun order(id: String = orderId, tracking: String? = "LP00000001", status: String = "Awaiting delivery") =
        AliOrderImport(
            orderId = id, name = "AliExpress long product title", imageUrl = "https://img.example/1.jpg",
            trackingNumber = tracking, orderCreatedAt = now - 1_000_000, statusText = status,
            itemCount = 1, priceAmount = 12.5, priceCurrency = "USD", storeName = "Ali Store",
            itemUrl = "https://item.example/1"
        )

    private fun facts(
        order: AliOrderImport = order(),
        received: Boolean = false,
        notYetShipped: Boolean = false,
        parcelReceivedAt: Long? = null,
        sibling: TrackedPackage? = null
    ) = AssistantTakeover.AliFacts(
        order = order, tracking = order.trackingNumber?.trim().orEmpty(), received = received,
        notYetShipped = notYetShipped, itemCount = 1, photoUri = "file:///ali.jpg", itemPhotoUris = emptyList(),
        parcelReceivedAt = parcelReceivedAt, sibling = sibling
    )

    // --- which package is it -----------------------------------------------------

    @Test
    fun `an exact order id is a match, whatever the tracking number`() {
        val a = assistantPkg(1, orderNumber = orderId, tracking = "OTHER-12345")
        assertEquals(a, AssistantTakeover.find(orderId, "LP00000001", listOf(a, assistantPkg(2))))
        assertEquals(a, AssistantTakeover.find(" $orderId ", null, listOf(a)))
        // Not a part of it, not a longer one.
        assertNull(AssistantTakeover.find("82000000011", "", listOf(a)))
        assertNull(AssistantTakeover.find("820000000", "", listOf(a)))
    }

    @Test
    fun `an exact tracking number is a match, as tracking or local tracking, without case or spaces`() {
        val byTracking = assistantPkg(1, tracking = "lp00000001")
        assertEquals(byTracking, AssistantTakeover.find(orderId, " LP 0000 0001 ", listOf(byTracking)))
        val byLocal = assistantPkg(2, tracking = "CAINIAO-9999", local = "LP00000001")
        assertEquals(byLocal, AssistantTakeover.find(orderId, "LP00000001", listOf(byLocal)))
        // One character off is another parcel.
        assertNull(AssistantTakeover.find(orderId, "LP00000002", listOf(byTracking)))
        // No number, no match: packages without a number do not all match each other.
        assertNull(AssistantTakeover.find(orderId, "", listOf(assistantPkg(3))))
        assertNull(AssistantTakeover.find(orderId, null, listOf(assistantPkg(3))))
    }

    @Test
    fun `never matched by name, store or time`() {
        val sameName = assistantPkg(1, name = "AliExpress long product title")
        assertNull(AssistantTakeover.find(orderId, "LP00000001", listOf(sameName)))
    }

    @Test
    fun `a tracking match that names another order is that other order's`() {
        val other = assistantPkg(1, orderNumber = "8200000099", tracking = "LP00000001")
        assertNull(AssistantTakeover.find(orderId, "LP00000001", listOf(other)))
        assertEquals(other, AssistantTakeover.find("8200000099", "LP00000001", listOf(other)))
    }

    @Test
    fun `two possible packages are no match`() {
        val one = assistantPkg(1, tracking = "LP00000001")
        val two = assistantPkg(2, tracking = "X-55555555", local = "LP00000001")
        assertNull(AssistantTakeover.find(orderId, "LP00000001", listOf(one, two)))
    }

    @Test
    fun `only packages the assistant added are taken over`() {
        val manual = plainPkg(1, "LP00000001")
        val ali = plainPkg(2, "LP00000001", externalOrderId = "ali:8200000050")
        assertNull(AssistantTakeover.find(orderId, "LP00000001", listOf(manual, ali)))
    }

    @Test
    fun `one order sent as several parcels - only the parcel with this number is taken`() {
        val parcel1 = assistantPkg(1, sourceKey = "aliexpress:$orderId:1", orderNumber = orderId, tracking = "LP00000001")
        val parcel2 = assistantPkg(2, sourceKey = "aliexpress:$orderId:2", orderNumber = orderId, tracking = "LP00000002")
        val both = listOf(parcel1, parcel2)
        assertEquals(parcel1, AssistantTakeover.find(orderId, "LP00000001", both))
        assertEquals(parcel2, AssistantTakeover.find(orderId, "LP00000002", both))
        // AliExpress shows a number neither parcel has, or none yet: not clear which, so neither.
        assertNull(AssistantTakeover.find(orderId, "LP00000003", both))
        assertNull(AssistantTakeover.find(orderId, "", both))

        // After parcel 1 became the AliExpress order, parcel 2 is still the assistant's.
        val taken = AssistantTakeover.takeOver(parcel1, facts(), now)
        assertFalse(taken.isFromAssistant)
        assertEquals(parcel2, AssistantTakeover.find(orderId, "LP00000001", listOf(taken, parcel2)))
    }

    @Test
    fun `several orders under one tracking number - the first takes the package, the next ones join as usual`() {
        val a = assistantPkg(1, tracking = "LP00000001")
        val taken = AssistantTakeover.takeOver(a, facts(order("8200000001")), now)
        assertEquals("ali:8200000001", taken.externalOrderId)
        // The second order on the same number finds no assistant package left,
        // so the import adds it as a second order of the same parcel, as always.
        assertNull(AssistantTakeover.find("8200000002", "LP00000001", listOf(taken)))
    }

    // --- what the package becomes -------------------------------------------------

    @Test
    fun `takeover keeps the row and what is on it, and fills in the AliExpress data`() {
        val a = assistantPkg(7, orderNumber = orderId, tracking = "LP00000001", local = "IL-12345678")
            .copy(name = "My headphones", photoUri = "file:///mine.jpg")
        val taken = AssistantTakeover.takeOver(a, facts(), now)

        // Same row: the assistant's package_id and the activity list keep pointing at it.
        assertEquals(7L, taken.id)
        assertEquals("ali:$orderId", taken.externalOrderId)
        assertFalse(taken.isFromAssistant)
        // Kept.
        assertEquals("My headphones", taken.name)
        assertEquals("file:///mine.jpg", taken.photoUri)
        assertEquals("IL-12345678", taken.localTrackingNumber)
        assertEquals("LP00000001", taken.trackingNumber)
        assertEquals("Email Store", taken.storeName)
        assertEquals(DestCarrierInfo("Example Post", null, null, null), taken.destCarrier)
        assertEquals(PackageStatus.SHIPPED, taken.status)
        assertEquals(a.assistantEvents, taken.assistantEvents)
        assertEquals(a.lastEvent, taken.lastEvent)
        assertFalse(taken.isReceived)
        // From AliExpress.
        assertEquals(12.5, taken.priceAmount!!, 0.0)
        assertEquals("USD", taken.priceCurrency)
        assertEquals("https://item.example/1", taken.aliUrl)
        assertEquals(now - 1_000_000, taken.createdAt)
        assertEquals(orderId, taken.orderNumber)
    }

    @Test
    fun `empty values are filled from AliExpress`() {
        val a = assistantPkg(7, orderNumber = orderId).copy(name = "", storeName = null)
        val taken = AssistantTakeover.takeOver(a, facts(), now)
        assertEquals("AliExpress long product title", taken.name)
        assertEquals("file:///ali.jpg", taken.photoUri)
        assertEquals("Ali Store", taken.storeName)
        // It got its tracking number now, so the carrier is asked on the next refresh.
        assertEquals("LP00000001", taken.trackingNumber)
        assertEquals(0L, taken.lastUpdated)
        assertEquals("ali:$orderId", taken.externalOrderId)
    }

    @Test
    fun `a different tracking number already on the package is kept and protected from Full Sync`() {
        val a = assistantPkg(7, orderNumber = orderId, tracking = "TYPED-BY-HAND1")
        val taken = AssistantTakeover.takeOver(a, facts(), now)
        assertEquals("TYPED-BY-HAND1", taken.trackingNumber)
        assertEquals("ali-edited:$orderId", taken.externalOrderId)
        // Also while AliExpress has no number yet.
        val early = AssistantTakeover.takeOver(a, facts(order(tracking = null)), now)
        assertEquals("TYPED-BY-HAND1", early.trackingNumber)
        assertEquals("ali-edited:$orderId", early.externalOrderId)
        // The same number written differently is the same number.
        val same = AssistantTakeover.takeOver(
            assistantPkg(8, orderNumber = orderId, tracking = "lp 00000001"), facts(), now
        )
        assertEquals("LP00000001", same.trackingNumber)
        assertEquals("ali:$orderId", same.externalOrderId)
    }

    @Test
    fun `a received package stays received and does not come back`() {
        val a = assistantPkg(7, orderNumber = orderId, tracking = "LP00000001", isReceived = true)
        // It is still found, so the import does not add a fresh active copy.
        assertEquals(a, AssistantTakeover.find(orderId, "LP00000001", listOf(a)))
        val taken = AssistantTakeover.takeOver(a, facts(), now)
        assertTrue(taken.isReceived)
        assertEquals(now - 100, taken.receivedAt)
    }

    @Test
    fun `an order AliExpress shows as completed becomes received`() {
        val taken = AssistantTakeover.takeOver(
            assistantPkg(7, orderNumber = orderId), facts(order(status = "Completed"), received = true), now
        )
        assertTrue(taken.isReceived)
        assertEquals(now, taken.receivedAt)
        assertEquals(PackageStatus.DELIVERED, taken.status)
    }

    @Test
    fun `a parcel the user already marked received takes the package with it`() {
        val taken = AssistantTakeover.takeOver(
            assistantPkg(7, orderNumber = orderId), facts(parcelReceivedAt = now - 777), now
        )
        assertTrue(taken.isReceived)
        assertEquals(now - 777, taken.receivedAt)
        // Not when the package keeps a different number: then it is not that parcel.
        val other = AssistantTakeover.takeOver(
            assistantPkg(8, orderNumber = orderId, tracking = "TYPED-BY-HAND1"), facts(parcelReceivedAt = now - 777), now
        )
        assertFalse(other.isReceived)
    }

    @Test
    fun `it shares the carrier history of the parcel it joins`() {
        val event = TrackingEvent(now - 50, "", "Arrived at sorting center", "Arrived", "GTMS", null)
        val sibling = plainPkg(3, "LP00000001", externalOrderId = "ali:8200000002")
            .copy(events = listOf(event), status = PackageStatus.CUSTOMS, statusDescription = "At customs")
        val taken = AssistantTakeover.takeOver(assistantPkg(7, orderNumber = orderId), facts(sibling = sibling), now)
        assertEquals(listOf(event), taken.events)
        assertEquals(PackageStatus.CUSTOMS, taken.status)
        assertEquals(9_000L, taken.lastUpdated)
        // The assistant's own report is still in the history.
        assertEquals(2, taken.timeline.size)
        assertEquals(event, taken.lastEvent)
    }

    @Test
    fun `Full Sync treats it like any AliExpress order afterwards`() {
        // What ImportAliOrderUseCase.isRemovableAsCancelled checks.
        fun removableWhenVanished(pkg: TrackedPackage) =
            pkg.externalOrderId.orEmpty().startsWith("ali:") && pkg.status == PackageStatus.NOT_YET_SENT &&
                pkg.trackingNumber.isBlank() && !pkg.isReceived

        val a = assistantPkg(7, orderNumber = orderId)
        // As an assistant package Full Sync never removes it.
        assertFalse(removableWhenVanished(a))
        // Not shipped on AliExpress: an ordinary "to ship" order, removed if it is cancelled or vanishes.
        val waiting = AssistantTakeover.takeOver(a, facts(order(tracking = null, status = "Ready to ship"), notYetShipped = true), now)
        assertEquals(PackageStatus.NOT_YET_SENT, waiting.status)
        assertTrue(removableWhenVanished(waiting))
        // Shipped, received, or with a number of its own: never removed.
        assertFalse(removableWhenVanished(AssistantTakeover.takeOver(a, facts(), now)))
        assertFalse(removableWhenVanished(AssistantTakeover.takeOver(a.copy(isReceived = true), facts(order(tracking = null), notYetShipped = true), now)))
        val ownNumber = assistantPkg(8, orderNumber = orderId, tracking = "TYPED-BY-HAND1")
        assertFalse(removableWhenVanished(AssistantTakeover.takeOver(ownNumber, facts(order(tracking = null), notYetShipped = true), now)))
    }

    // --- the AliExpress package was there first ------------------------------------

    @Test
    fun `an assistant package on the same number is joined into the existing AliExpress package`() {
        val ali = plainPkg(5, "LP00000001", externalOrderId = "ali:$orderId").copy(photoUri = "file:///ali.jpg")
        val twin = assistantPkg(9, tracking = "lp00000001", local = "IL-12345678")
        val unrelated = assistantPkg(10, tracking = "LP00000077")
        assertEquals(twin, AssistantTakeover.findForMerge(ali, listOf(ali, twin, unrelated)))

        val merged = AssistantTakeover.merge(ali, twin)
        assertEquals(5L, merged.id)
        assertEquals("ali:$orderId", merged.externalOrderId)
        assertEquals("Other 5", merged.name)
        assertEquals("file:///ali.jpg", merged.photoUri)
        assertEquals("IL-12345678", merged.localTrackingNumber)
        assertEquals("Example Post", merged.destCarrier?.name)
        assertEquals(twin.assistantEvents, merged.assistantEvents)
        // No carrier history yet, so the assistant's status shows.
        assertEquals(PackageStatus.SHIPPED, merged.status)
    }

    @Test
    fun `joining never overrides what the AliExpress package has`() {
        val event = TrackingEvent(now, "", "Delivered to mailbox", "Delivered", "GTMS", null)
        val ali = plainPkg(5, "LP00000001", externalOrderId = "ali:$orderId").copy(
            localTrackingNumber = "USER-7654321", events = listOf(event), status = PackageStatus.OUT_FOR_DELIVERY,
            destCarrier = DestCarrierInfo("Real Post", "1", null, null)
        )
        val merged = AssistantTakeover.merge(ali, assistantPkg(9, tracking = "LP00000001", local = "IL-12345678"))
        assertEquals("USER-7654321", merged.localTrackingNumber)
        assertEquals("Real Post", merged.destCarrier?.name)
        assertEquals(PackageStatus.OUT_FOR_DELIVERY, merged.status)
        assertEquals(event, merged.lastEvent)
    }

    @Test
    fun `joining keeps a received mark from either side`() {
        val ali = plainPkg(5, "LP00000001", externalOrderId = "ali:$orderId")
        val merged = AssistantTakeover.merge(ali, assistantPkg(9, tracking = "LP00000001", isReceived = true))
        assertTrue(merged.isReceived)
        assertEquals(now - 100, merged.receivedAt)
    }

    @Test
    fun `nothing is joined when it is not clear or not the same parcel`() {
        val ali = plainPkg(5, "LP00000001", externalOrderId = "ali:$orderId")
        // Two assistant packages on the number.
        assertNull(AssistantTakeover.findForMerge(ali, listOf(assistantPkg(9, tracking = "LP00000001"), assistantPkg(10, tracking = "LP00000001"))))
        // It names another order.
        assertNull(AssistantTakeover.findForMerge(ali, listOf(assistantPkg(9, orderNumber = "8200000099", tracking = "LP00000001"))))
        // A manual package on the same number is the user's; it stays.
        assertNull(AssistantTakeover.findForMerge(ali, listOf(plainPkg(11, "LP00000001"))))
        // An AliExpress package without a number matches nothing.
        assertNull(AssistantTakeover.findForMerge(ali.copy(trackingNumber = ""), listOf(assistantPkg(9))))
    }

    // --- afterwards ------------------------------------------------------------------

    @Test
    fun `Undo of the original add is off once the package is an AliExpress order`() {
        fun entry(reason: String?, state: String = "applied") = AssistantActivity(
            id = 1, type = "add_package", state = state, reason = reason, packageId = 7,
            packageName = "Headphones", summary = "", createdAt = now
        )
        assertTrue(entry(reason = null).canUndo)
        val takenOver = entry(reason = AssistantTakeover.REASON_TAKEN_OVER)
        assertFalse(takenOver.canUndo)
        assertTrue(takenOver.isTakenOver)
        assertFalse(entry(reason = null, state = "undone").canUndo)
    }

    @Test
    fun `the assistant cannot add the parcel again after the takeover`() {
        val a = assistantPkg(7, sourceKey = "aliexpress:$orderId", orderNumber = orderId)
        val taken = AssistantTakeover.takeOver(a, facts(), now)
        val context = AssistantContext(
            connected = true, abilities = AssistantAbility.entries.toSet(), nowMs = now,
            packages = listOf(taken),
            // The key table still holds the key, pointing at the same row.
            seenSourceKeys = mapOf("aliexpress:$orderId" to 7L)
        )
        fun add(vararg fields: Pair<String, String>) = CloudCommand(
            id = "c", type = "add_package", packageId = null, value = null,
            text = mapOf("name" to "Headphones") + fields
        )
        val duplicate = AssistantDecision.Reject("duplicate", 7L)
        assertEquals(duplicate, AssistantCommandValidator.validate(add("source_key" to "aliexpress:$orderId"), context))
        // Under a new key it is still caught, by the order id and by the tracking number.
        assertEquals(duplicate, AssistantCommandValidator.validate(add("source_key" to "other:1", "order_id" to orderId), context))
        assertEquals(duplicate, AssistantCommandValidator.validate(add("source_key" to "other:2", "tracking" to "LP00000001"), context))
    }
}
