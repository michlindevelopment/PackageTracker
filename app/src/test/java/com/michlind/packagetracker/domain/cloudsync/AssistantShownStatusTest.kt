package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/**
 * Which status a package shows when both its carrier and the user's
 * assistant have said something.
 */
class AssistantShownStatusTest {

    private val now = 1_800_000_000_000L
    private val utc = ZoneOffset.UTC
    private val hour = 3_600_000L

    private fun carrierEvent(time: Long) = TrackingEvent(
        time = time, timeStr = "", description = "Carrier line", standardDescription = "", actionCode = "GTMS",
        groupDescription = null
    )

    private fun pkg(
        status: PackageStatus = PackageStatus.CUSTOMS_IMPORT,
        events: List<TrackingEvent> = listOf(carrierEvent(now - 10 * hour)),
        assistantEvents: List<TrackingEvent> = emptyList(),
        carrierStatus: PackageStatus? = null
    ) = TrackedPackage(
        id = 34, trackingNumber = "LP0001", name = "Battery", photoUri = null, status = status,
        statusDescription = "Import customs clearance started", lastEvent = events.maxByOrNull { it.time },
        events = events, lastUpdated = 5_000L, isReceived = false, createdAt = 0L, estimatedDeliveryTime = null,
        daysInTransit = null, originCountry = null, destCountry = null, externalOrderId = "ali:8200000001",
        assistantEvents = assistantEvents, carrierStatus = carrierStatus
    )

    private fun report(status: PackageStatus?, eventAtMs: Long?, text: String? = null) =
        UpdateTrackingRequest(packageId = 34, status = status, eventAtMs = eventAtMs, eventText = text)

    private fun line(status: PackageStatus?, eventAtMs: Long?) = AssistantPackages.event(status, null, eventAtMs, now, utc)

    // --- the order of statuses ----------------------------------------------

    @Test
    fun `inside the delivery step, arriving comes before the courier and the courier before the pickup point`() {
        val order = listOf(
            PackageStatus.ORDER_PLACED, PackageStatus.SHIPPED, PackageStatus.CUSTOMS_EXPORT, PackageStatus.IN_FLIGHT,
            PackageStatus.CUSTOMS_IMPORT, PackageStatus.ARRIVING, PackageStatus.OUT_FOR_DELIVERY,
            PackageStatus.AWAITING_PICKUP, PackageStatus.DELIVERED
        )
        assertEquals(order, order.sortedBy(AssistantPackages::rank))
        assertEquals(order.size, order.map(AssistantPackages::rank).toSet().size)
    }

    // --- a report on a package the carrier tracks ---------------------------

    @Test
    fun `a newer report that is further along is shown`() {
        // The local courier says it waits at the pickup point; the carrier still shows customs.
        val updated = AssistantPackages.applyUpdate(pkg(), report(PackageStatus.AWAITING_PICKUP, now - hour), now, utc)
        assertEquals(PackageStatus.AWAITING_PICKUP, updated.status)
        assertEquals(PackageStatus.CUSTOMS_IMPORT, updated.carrierStatus)
        // The carrier's own text is not rewritten.
        assertEquals("Import customs clearance started", updated.statusDescription)
        assertFalse(updated.isReceived)
    }

    @Test
    fun `a report older than the carrier's latest event only adds a line`() {
        val updated = AssistantPackages.applyUpdate(pkg(), report(PackageStatus.AWAITING_PICKUP, now - 11 * hour), now, utc)
        assertEquals(PackageStatus.CUSTOMS_IMPORT, updated.status)
        assertEquals(1, updated.assistantEvents.size)
    }

    @Test
    fun `a newer report that is not further along only adds a line`() {
        val before = pkg(status = PackageStatus.OUT_FOR_DELIVERY)
        for (status in listOf(PackageStatus.SHIPPED, PackageStatus.ARRIVING, PackageStatus.OUT_FOR_DELIVERY)) {
            val updated = AssistantPackages.applyUpdate(before, report(status, now - hour), now, utc)
            assertEquals(status.name, PackageStatus.OUT_FOR_DELIVERY, updated.status)
            assertEquals(1, updated.assistantEvents.size)
        }
    }

    @Test
    fun `without a time the report only adds a line`() {
        val updated = AssistantPackages.applyUpdate(pkg(), report(PackageStatus.AWAITING_PICKUP, null), now, utc)
        assertEquals(PackageStatus.CUSTOMS_IMPORT, updated.status)
        assertFalse(updated.assistantEvents.single().reportedTimeKnown)
        assertEquals(PackageStatus.AWAITING_PICKUP.name, updated.assistantEvents.single().reportedStatus)
    }

    @Test
    fun `with a time in the future the report only adds a line`() {
        val updated = AssistantPackages.applyUpdate(pkg(), report(PackageStatus.AWAITING_PICKUP, now + hour), now, utc)
        assertEquals(PackageStatus.CUSTOMS_IMPORT, updated.status)
        assertFalse(updated.assistantEvents.single().reportedTimeKnown)
    }

    @Test
    fun `a problem from the assistant never changes the status`() {
        val updated = AssistantPackages.applyUpdate(
            pkg(), report(PackageStatus.EXCEPTION, now - hour, "Address problem"), now, utc
        )
        assertEquals(PackageStatus.CUSTOMS_IMPORT, updated.status)
        assertEquals("Address problem", updated.assistantEvents.single().description)
    }

    @Test
    fun `a problem the carrier reports is never covered up`() {
        val before = pkg(status = PackageStatus.EXCEPTION)
        val updated = AssistantPackages.applyUpdate(before, report(PackageStatus.AWAITING_PICKUP, now - hour), now, utc)
        assertEquals(PackageStatus.EXCEPTION, updated.status)
    }

    @Test
    fun `delivered from the assistant is shown but never marks the package as received`() {
        val updated = AssistantPackages.applyUpdate(pkg(), report(PackageStatus.DELIVERED, now - hour), now, utc)
        assertEquals(PackageStatus.DELIVERED, updated.status)
        assertFalse(updated.isReceived)
        assertEquals(0L, updated.receivedAt)
    }

    // --- refreshes afterwards ------------------------------------------------

    @Test
    fun `a refresh without new carrier events does not flip it back`() {
        val reports = listOf(line(PackageStatus.AWAITING_PICKUP, now - hour))
        // What every refresh computes: same carrier status, same latest event.
        repeat(3) {
            assertEquals(
                PackageStatus.AWAITING_PICKUP,
                AssistantPackages.shownStatus(PackageStatus.CUSTOMS_IMPORT, now - 10 * hour, reports)
            )
        }
    }

    @Test
    fun `a carrier event newer than the report puts the carrier back in charge`() {
        val reports = listOf(line(PackageStatus.AWAITING_PICKUP, now - hour))
        assertEquals(
            PackageStatus.ARRIVING,
            AssistantPackages.shownStatus(PackageStatus.ARRIVING, now - hour + 1, reports)
        )
        // An event at the very same moment is not newer than the report either way round.
        assertEquals(
            PackageStatus.ARRIVING,
            AssistantPackages.shownStatus(PackageStatus.ARRIVING, now - hour, reports)
        )
    }

    @Test
    fun `the carrier catching up with an older event keeps the report shown`() {
        val reports = listOf(line(PackageStatus.AWAITING_PICKUP, now - hour))
        assertEquals(
            PackageStatus.AWAITING_PICKUP,
            AssistantPackages.shownStatus(PackageStatus.ARRIVING, now - 2 * hour, reports)
        )
    }

    @Test
    fun `of several reports the newest that qualifies counts`() {
        val reports = listOf(
            line(PackageStatus.OUT_FOR_DELIVERY, now - 3 * hour),
            line(PackageStatus.AWAITING_PICKUP, now - hour),
            line(PackageStatus.SHIPPED, now - hour / 2),
            line(PackageStatus.DELIVERED, null)
        )
        assertEquals(
            PackageStatus.AWAITING_PICKUP,
            AssistantPackages.shownStatus(PackageStatus.CUSTOMS_IMPORT, now - 10 * hour, reports)
        )
    }

    @Test
    fun `lines stored without a status change nothing`() {
        val old = line(null, now - hour).copy(reportedStatus = null, reportedTimeKnown = false)
        assertEquals(
            PackageStatus.CUSTOMS_IMPORT,
            AssistantPackages.shownStatus(PackageStatus.CUSTOMS_IMPORT, now - 10 * hour, listOf(old))
        )
    }

    // --- Undo ----------------------------------------------------------------

    @Test
    fun `undo takes the report away and shows the carrier's status again`() {
        val before = pkg(carrierStatus = PackageStatus.CUSTOMS_IMPORT)
        val updated = AssistantPackages.applyUpdate(before, report(PackageStatus.AWAITING_PICKUP, now - hour), now, utc)
        assertEquals(PackageStatus.AWAITING_PICKUP, updated.status)

        val undone = AssistantPackages.undoUpdate(
            updated, AssistantPackages.undoState(before), AssistantPackages.undoState(updated)
        )
        assertEquals(PackageStatus.CUSTOMS_IMPORT, undone.status)
        assertTrue(undone.assistantEvents.isEmpty())
    }

    @Test
    fun `undo of a report that only became visible later also shows the carrier's status again`() {
        // The report was stored as a line; a later refresh started showing it.
        val reported = line(PackageStatus.AWAITING_PICKUP, now - hour)
        val before = pkg()
        val applied = before.copy(assistantEvents = listOf(reported))
        val shown = applied.copy(status = PackageStatus.AWAITING_PICKUP, carrierStatus = PackageStatus.CUSTOMS_IMPORT)

        val undone = AssistantPackages.undoUpdate(
            shown, AssistantPackages.undoState(before), AssistantPackages.undoState(applied)
        )
        assertEquals(PackageStatus.CUSTOMS_IMPORT, undone.status)
    }

    @Test
    fun `undo of one report leaves another one showing`() {
        val first = AssistantPackages.applyUpdate(pkg(), report(PackageStatus.OUT_FOR_DELIVERY, now - 3 * hour), now, utc)
        val second = AssistantPackages.applyUpdate(first, report(PackageStatus.AWAITING_PICKUP, now - hour), now, utc)
        assertEquals(PackageStatus.AWAITING_PICKUP, second.status)

        val undone = AssistantPackages.undoUpdate(
            second, AssistantPackages.undoState(first), AssistantPackages.undoState(second)
        )
        assertEquals(PackageStatus.OUT_FOR_DELIVERY, undone.status)
    }

    // --- reports from before the status was stored with the line -------------

    @Test
    fun `an earlier report with a known time counts at once`() {
        // Package 34 of the real case: applied as a line only, status still customs.
        val old = line(null, now - hour).copy(description = "Waiting at the pickup point", reportedTimeKnown = false)
        val before = pkg(assistantEvents = listOf(old))
        val handledAt = now - hour / 2

        val fixed = AssistantPackages.withReportedStatus(before, PackageStatus.AWAITING_PICKUP, handledAt) { it == old }
        assertEquals(PackageStatus.AWAITING_PICKUP, fixed.status)
        assertEquals(PackageStatus.CUSTOMS_IMPORT, fixed.carrierStatus)
        assertTrue(fixed.assistantEvents.single().reportedTimeKnown)
    }

    @Test
    fun `an earlier report without a time of its own stays a line`() {
        val handledAt = now - hour
        // Dated the moment the phone received it.
        val old = line(null, handledAt - 5).copy(reportedTimeKnown = false)
        val before = pkg(assistantEvents = listOf(old))

        val fixed = AssistantPackages.withReportedStatus(before, PackageStatus.AWAITING_PICKUP, handledAt) { true }
        assertEquals(PackageStatus.CUSTOMS_IMPORT, fixed.status)
        assertFalse(fixed.assistantEvents.single().reportedTimeKnown)
    }

    @Test
    fun `a line that already has its status is left alone`() {
        val current = line(PackageStatus.OUT_FOR_DELIVERY, now - hour)
        val before = pkg(assistantEvents = listOf(current))
        assertEquals(before, AssistantPackages.withReportedStatus(before, PackageStatus.DELIVERED, now) { true })
    }

    // --- a package no carrier tracks -----------------------------------------

    @Test
    fun `without carrier events the newest report decides and an older one never moves it back`() {
        val start = pkg(status = PackageStatus.ORDER_PLACED, events = emptyList())
        val onTheWay = AssistantPackages.applyUpdate(start, report(PackageStatus.OUT_FOR_DELIVERY, now - hour), now, utc)
        assertEquals(PackageStatus.OUT_FOR_DELIVERY, onTheWay.status)
        assertNull(onTheWay.carrierStatus)

        val late = AssistantPackages.applyUpdate(onTheWay, report(PackageStatus.SHIPPED, now - 5 * hour), now, utc)
        assertEquals(PackageStatus.OUT_FOR_DELIVERY, late.status)
        assertEquals(2, late.assistantEvents.size)
    }

    @Test
    fun `without carrier events a report without a status keeps the stage and becomes the latest line`() {
        val start = pkg(status = PackageStatus.ORDER_PLACED, events = emptyList())
        val shipped = AssistantPackages.applyUpdate(start, report(PackageStatus.IN_TRANSIT, now - 2 * hour), now, utc)
        val unclear = AssistantPackages.applyUpdate(
            shipped, report(null, now - hour, "Your parcel is being processed"), now, utc
        )
        assertEquals(PackageStatus.IN_TRANSIT, unclear.status)
        assertEquals("Your parcel is being processed", unclear.lastEvent?.description)
    }
}
