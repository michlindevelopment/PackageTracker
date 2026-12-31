package com.michlind.packagetracker.domain.cloudsync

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

class AssistantPackagesTest {

    private val now = 1_800_000_000_000L
    private val utc = ZoneOffset.UTC

    private fun carrierEvent(time: Long, text: String) = TrackingEvent(
        time = time, timeStr = "", description = text, standardDescription = text, actionCode = "GTMS", groupDescription = null
    )

    private fun pkg(
        tracking: String = "MANUAL-0002",
        events: List<TrackingEvent> = emptyList(),
        status: PackageStatus = PackageStatus.IN_TRANSIT
    ) = TrackedPackage(
        id = 2,
        trackingNumber = tracking,
        name = "Phone case",
        photoUri = null,
        status = status,
        statusDescription = "On the way",
        lastEvent = events.maxByOrNull { it.time },
        events = events,
        lastUpdated = 5_000L,
        isReceived = false,
        createdAt = 0L,
        estimatedDeliveryTime = null,
        daysInTransit = null,
        originCountry = null,
        destCountry = null
    )

    // --- refresh protection -------------------------------------------------

    @Test
    fun `a carrier answer without events never replaces what the assistant reported`() {
        assertTrue(AssistantPackages.keepAssistantState(hasAssistantReports = true, carrierEventCount = 0))
    }

    @Test
    fun `a carrier answer with events wins`() {
        assertFalse(AssistantPackages.keepAssistantState(hasAssistantReports = true, carrierEventCount = 1))
        assertFalse(AssistantPackages.keepAssistantState(hasAssistantReports = true, carrierEventCount = 12))
    }

    @Test
    fun `packages the assistant never touched refresh as before`() {
        assertFalse(AssistantPackages.keepAssistantState(hasAssistantReports = false, carrierEventCount = 0))
        assertFalse(AssistantPackages.keepAssistantState(hasAssistantReports = false, carrierEventCount = 3))
    }

    // --- a new package --------------------------------------------------------

    @Test
    fun `a new package carries the assistant marker and its first report`() {
        val added = AssistantPackages.newPackage(
            AddPackageRequest(
                name = "Wireless headphones", sourceKey = "shop:112-1", tracking = "LX123456789DE",
                localTracking = "IL-99999999", orderId = "112-1", store = "Example Shop", courier = "Example Post",
                status = PackageStatus.SHIPPED, eventText = "Handed to the courier", eventAtMs = now - 1000,
                etaMs = now + 5000
            ),
            nowMs = now,
            zone = utc
        )
        assertEquals("assistant:shop:112-1", added.externalOrderId)
        assertTrue(added.isFromAssistant)
        assertEquals("shop:112-1", added.assistantSourceKey)
        assertEquals("112-1", added.orderNumber)
        assertEquals("LX123456789DE", added.trackingNumber)
        assertEquals("IL-99999999", added.localTrackingNumber)
        assertEquals("Example Shop", added.storeName)
        assertEquals("Example Post", added.destCarrier?.name)
        assertEquals(PackageStatus.SHIPPED, added.status)
        assertEquals(now + 5000, added.estimatedDeliveryTime)
        assertEquals(now, added.createdAt)
        // The carrier's own list is empty; the report lives in the assistant's list.
        assertTrue(added.events.isEmpty())
        val report = added.assistantEvents.single()
        assertEquals("Handed to the courier", report.description)
        assertEquals(now - 1000, report.time)
        assertEquals("ASSISTANT", report.actionCode)
        assertEquals(report, added.lastEvent)
        assertEquals(listOf(report), added.timeline)
        // Never received by the assistant's word.
        assertFalse(added.isReceived)
        // Looked up at the carrier on the next refresh.
        assertEquals(0L, added.lastUpdated)
    }

    @Test
    fun `a minimal new package is an order that was placed`() {
        val added = AssistantPackages.newPackage(AddPackageRequest(name = "Cable", sourceKey = "shop:1"), now, utc)
        assertEquals(PackageStatus.ORDER_PLACED, added.status)
        assertEquals("", added.trackingNumber)
        assertNull(added.destCarrier)
        // Nothing was reported, so the line does not claim a status.
        assertEquals(AssistantPackages.ADDED_LINE, added.assistantEvents.single().description)
        assertNull(added.assistantEvents.single().reportedStatus)
        assertEquals(now, added.assistantEvents.single().time)
    }

    @Test
    fun `delivered by the assistant is shown as delivered but not marked received`() {
        val added = AssistantPackages.newPackage(
            AddPackageRequest(name = "Cable", sourceKey = "shop:1", status = PackageStatus.DELIVERED), now, utc
        )
        assertEquals(PackageStatus.DELIVERED, added.status)
        assertFalse(added.isReceived)

        val updated = AssistantPackages.applyUpdate(
            pkg(), UpdateTrackingRequest(packageId = 2, status = PackageStatus.DELIVERED), now, utc
        )
        assertEquals(PackageStatus.DELIVERED, updated.status)
        assertFalse(updated.isReceived)
    }

    // --- an update --------------------------------------------------------------

    @Test
    fun `without carrier events the assistant's status is shown`() {
        val updated = AssistantPackages.applyUpdate(
            pkg(),
            UpdateTrackingRequest(
                packageId = 2, status = PackageStatus.OUT_FOR_DELIVERY, eventText = "Out for delivery today",
                eventAtMs = now - 60_000, courier = "Example Post", etaMs = now + 1000, localTracking = "IL-12345678"
            ),
            now, utc
        )
        assertEquals(PackageStatus.OUT_FOR_DELIVERY, updated.status)
        assertEquals(PackageStatus.OUT_FOR_DELIVERY.displayName, updated.statusDescription)
        assertEquals("Out for delivery today", updated.assistantEvents.single().description)
        assertEquals(updated.assistantEvents.single(), updated.lastEvent)
        assertEquals("Example Post", updated.destCarrier?.name)
        assertEquals(now + 1000, updated.estimatedDeliveryTime)
        assertEquals("IL-12345678", updated.localTrackingNumber)
        assertEquals("MANUAL-0002", updated.trackingNumber)
        assertEquals(5_000L, updated.lastUpdated)
    }

    @Test
    fun `with carrier events the carrier keeps the status and the report is one more line`() {
        val carrier = listOf(carrierEvent(now - 10_000, "Arrived at sorting center"))
        val before = pkg(events = carrier, status = PackageStatus.IN_TRANSIT)
        val updated = AssistantPackages.applyUpdate(
            before,
            UpdateTrackingRequest(
                packageId = 2, status = PackageStatus.OUT_FOR_DELIVERY, eventText = "Out for delivery today",
                eventAtMs = now - 60_000
            ),
            now, utc
        )
        assertEquals(PackageStatus.IN_TRANSIT, updated.status)
        assertEquals("On the way", updated.statusDescription)
        assertEquals(carrier, updated.events)
        assertEquals(1, updated.assistantEvents.size)
        // Newest first, across both sources; the carrier's line is newer here.
        assertEquals(listOf("Arrived at sorting center", "Out for delivery today"), updated.timeline.map { it.description })
        assertEquals("Arrived at sorting center", updated.lastEvent?.description)
    }

    @Test
    fun `a new tracking number is looked up at once and keeps carrier details`() {
        val before = pkg().copy(destCarrier = DestCarrierInfo("Old Post", "123", "u", "e"))
        val updated = AssistantPackages.applyUpdate(
            before, UpdateTrackingRequest(packageId = 2, tracking = "NEW-1234567", courier = "New Post"), now, utc
        )
        assertEquals("NEW-1234567", updated.trackingNumber)
        assertEquals(0L, updated.lastUpdated)
        assertEquals(DestCarrierInfo("New Post", "123", "u", "e"), updated.destCarrier)
        // No status and no text: no line is invented.
        assertTrue(updated.assistantEvents.isEmpty())
    }

    @Test
    fun `reports pile up newest first`() {
        val first = AssistantPackages.applyUpdate(
            pkg(), UpdateTrackingRequest(2, status = PackageStatus.SHIPPED, eventAtMs = now - 5000), now, utc
        )
        val second = AssistantPackages.applyUpdate(
            first, UpdateTrackingRequest(2, status = PackageStatus.CUSTOMS, eventAtMs = now - 1000), now, utc
        )
        assertEquals(listOf(now - 1000, now - 5000), second.assistantEvents.map { it.time })
        assertEquals(PackageStatus.CUSTOMS, second.status)
    }

    // --- undo -----------------------------------------------------------------------

    private val request = UpdateTrackingRequest(
        packageId = 2, tracking = "NEW-1234567", localTracking = "IL-12345678", courier = "Example Post",
        status = PackageStatus.OUT_FOR_DELIVERY, eventText = "Out for delivery today", eventAtMs = now - 60_000,
        etaMs = now + 1000
    )

    @Test
    fun `undo puts everything back when nothing else changed`() {
        val before = pkg()
        val after = AssistantPackages.applyUpdate(before, request, now, utc)
        val restored = AssistantPackages.undoUpdate(
            after, AssistantPackages.undoState(before), AssistantPackages.undoState(after)
        )
        assertEquals(AssistantPackages.undoState(before), AssistantPackages.undoState(restored))
        assertEquals("MANUAL-0002", restored.trackingNumber)
        assertNull(restored.localTrackingNumber)
        assertNull(restored.destCarrier)
        assertEquals(PackageStatus.IN_TRANSIT, restored.status)
        assertEquals("On the way", restored.statusDescription)
        assertNull(restored.estimatedDeliveryTime)
        assertTrue(restored.assistantEvents.isEmpty())
        assertNull(restored.lastEvent)
        // The old number has to be looked up again.
        assertEquals(0L, restored.lastUpdated)
    }

    @Test
    fun `undo keeps whatever changed after the update`() {
        val before = pkg()
        val after = AssistantPackages.applyUpdate(before, request, now, utc)
        // Since then: the carrier answered (new status, events), the user typed another local number.
        val carrier = listOf(carrierEvent(now, "Delivered to the mailbox"))
        val later = after.copy(
            status = PackageStatus.DELIVERED,
            statusDescription = "Delivered",
            events = carrier,
            localTrackingNumber = "USER-7654321"
        )
        val restored = AssistantPackages.undoUpdate(
            later, AssistantPackages.undoState(before), AssistantPackages.undoState(after)
        )
        assertEquals(PackageStatus.DELIVERED, restored.status)
        assertEquals("Delivered", restored.statusDescription)
        assertEquals("USER-7654321", restored.localTrackingNumber)
        assertEquals(carrier, restored.events)
        // What is still as the update left it goes back.
        assertEquals("MANUAL-0002", restored.trackingNumber)
        assertNull(restored.estimatedDeliveryTime)
        assertTrue(restored.assistantEvents.isEmpty())
        assertEquals("Delivered to the mailbox", restored.lastEvent?.description)
    }

    @Test
    fun `a price alone changes the price alone, and undo takes it back`() {
        val before = pkg().copy(isReceived = true, priceAmount = 5.0, priceCurrency = "US $")
        val after = AssistantPackages.applyUpdate(
            before, UpdateTrackingRequest(2, price = AssistantPrice(129.9, "ILS")), now, utc
        )
        assertEquals(before.copy(priceAmount = 129.9, priceCurrency = "ILS"), after)
        fun undo(current: TrackedPackage) =
            AssistantPackages.undoUpdate(current, AssistantPackages.undoState(before), AssistantPackages.undoState(after))
        assertEquals(before, undo(after))
        // The user typed another one since: that stays.
        assertEquals(99.0, undo(after.copy(priceAmount = 99.0)).priceAmount!!, 0.0)
        // Undo of a first price leaves none.
        val none = pkg()
        val first = AssistantPackages.applyUpdate(none, UpdateTrackingRequest(2, price = AssistantPrice(1.0, "ILS")), now, utc)
        assertEquals(none, AssistantPackages.undoUpdate(first, AssistantPackages.undoState(none), AssistantPackages.undoState(first)))
    }

    @Test
    fun `a new package keeps its price`() {
        val added = AssistantPackages.newPackage(
            AddPackageRequest(name = "Cable", sourceKey = "shop:1", price = AssistantPrice(12.5, "USD")), now, utc
        )
        assertEquals(12.5, added.priceAmount!!, 0.0)
        assertEquals("USD", added.priceCurrency)
    }

    @Test
    fun `undo removes only the line of its own update`() {
        val first = AssistantPackages.applyUpdate(
            pkg(), UpdateTrackingRequest(2, status = PackageStatus.SHIPPED, eventAtMs = now - 5000), now, utc
        )
        val second = AssistantPackages.applyUpdate(
            first, UpdateTrackingRequest(2, status = PackageStatus.CUSTOMS, eventAtMs = now - 1000), now, utc
        )
        // Undo the first update after the second one happened.
        val restored = AssistantPackages.undoUpdate(
            second, AssistantPackages.undoState(pkg()), AssistantPackages.undoState(first)
        )
        assertEquals(listOf(now - 1000), restored.assistantEvents.map { it.time })
        // The status is the second update's by now, so it stays.
        assertEquals(PackageStatus.CUSTOMS, restored.status)
    }

    @Test
    fun `undo of an update that changed one thing touches nothing else`() {
        val before = pkg().copy(destCarrier = DestCarrierInfo("Old Post", "123", null, null), localTrackingNumber = "IL-00000001")
        val after = AssistantPackages.applyUpdate(before, UpdateTrackingRequest(2, etaMs = now + 1000), now, utc)
        val restored = AssistantPackages.undoUpdate(
            after, AssistantPackages.undoState(before), AssistantPackages.undoState(after)
        )
        assertEquals(before, restored)
    }

    @Test
    fun `the report line shows who said it and when`() {
        val event = AssistantPackages.event(PackageStatus.CUSTOMS, null, 1_767_260_400_000L, now, utc)
        assertEquals("2026-01-01 09:40", event.timeStr)
        assertEquals(PackageStatus.CUSTOMS.displayName, event.description)
        assertEquals("Reported by your assistant", event.standardDescription)
    }
}
