package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.cloudsync.AssistantStages.StepState
import com.michlind.packagetracker.domain.model.ASSISTANT_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStagesTest {

    private fun line(time: Long, status: PackageStatus?) = TrackingEvent(
        time = time, timeStr = "", description = "line", standardDescription = "line",
        actionCode = "", groupDescription = null, reportedStatus = status?.name
    )

    private fun carrierEvent(time: Long) = TrackingEvent(
        time = time, timeStr = "", description = "Accepted", standardDescription = "Accepted",
        actionCode = "GTMS", groupDescription = null
    )

    private fun pkg(
        status: PackageStatus,
        lines: List<TrackingEvent> = emptyList(),
        events: List<TrackingEvent> = emptyList(),
        fromAssistant: Boolean = true
    ) = TrackedPackage(
        id = 7,
        trackingNumber = "",
        name = "Wipers",
        photoUri = null,
        status = status,
        statusDescription = status.displayName,
        lastEvent = null,
        events = events,
        lastUpdated = 0L,
        isReceived = false,
        createdAt = 0L,
        estimatedDeliveryTime = null,
        daysInTransit = null,
        originCountry = null,
        destCountry = null,
        externalOrderId = if (fromAssistant) ASSISTANT_ORDER_PREFIX + "shop:1" else "ali:1",
        assistantEvents = lines.sortedByDescending { it.time }
    )

    private fun states(p: TrackedPackage) = AssistantStages.steps(p).map { it.state }

    // --- status to stage ----------------------------------------------------

    @Test
    fun `each status maps to its stage`() {
        val expected = mapOf(
            PackageStatus.ORDER_PLACED to AssistantStage.ORDERED,
            PackageStatus.SHIPPED to AssistantStage.ON_THE_WAY,
            PackageStatus.IN_TRANSIT to AssistantStage.ON_THE_WAY,
            PackageStatus.IN_FLIGHT to AssistantStage.ON_THE_WAY,
            PackageStatus.CUSTOMS_EXPORT to AssistantStage.ON_THE_WAY,
            PackageStatus.CUSTOMS_IMPORT to AssistantStage.ON_THE_WAY,
            PackageStatus.CUSTOMS to AssistantStage.ON_THE_WAY,
            PackageStatus.ARRIVING to AssistantStage.ON_THE_WAY,
            PackageStatus.OUT_FOR_DELIVERY to AssistantStage.DELIVERY,
            PackageStatus.AWAITING_PICKUP to AssistantStage.DELIVERY,
            PackageStatus.DELIVERED to AssistantStage.DELIVERED,
            PackageStatus.NOT_YET_SENT to null,
            PackageStatus.EXCEPTION to null,
            PackageStatus.UNKNOWN to null
        )
        PackageStatus.entries.forEach { assertEquals(it.name, expected[it], AssistantStages.stageOf(it)) }
    }

    @Test
    fun `the label of every reported status has no customs or flight wording`() {
        val labels = PackageStatus.entries.map { status ->
            AssistantStages.label(pkg(status, listOf(line(1, status))))
        }.toSet()
        assertEquals(
            setOf("Ordered", "On the way", "Out for delivery", "Ready for pickup", "Delivered", "Problem", "No status yet"),
            labels
        )
    }

    @Test
    fun `there are four steps and none is customs or flight`() {
        val steps = AssistantStages.steps(pkg(PackageStatus.CUSTOMS_IMPORT, listOf(line(1, PackageStatus.CUSTOMS_IMPORT))))
        assertEquals(listOf("Ordered", "On the way", "Delivery", "Delivered"), steps.map { it.label })
        assertEquals(listOf(StepState.SKIPPED, StepState.CURRENT, StepState.AHEAD, StepState.AHEAD), steps.map { it.state })
    }

    // --- reported, current, skipped ------------------------------------------

    @Test
    fun `reported steps carry the time of their report`() {
        val p = pkg(
            PackageStatus.OUT_FOR_DELIVERY,
            listOf(
                line(100, PackageStatus.ORDER_PLACED),
                line(200, PackageStatus.SHIPPED),
                line(250, PackageStatus.IN_TRANSIT),
                line(300, PackageStatus.OUT_FOR_DELIVERY)
            )
        )
        val steps = AssistantStages.steps(p)
        assertEquals(listOf(StepState.REPORTED, StepState.REPORTED, StepState.CURRENT, StepState.AHEAD), steps.map { it.state })
        // The oldest report of a step is when the package got there.
        assertEquals(listOf(100L, 200L, 300L, null), steps.map { it.time })
        assertEquals("Out for delivery", AssistantStages.label(p))
    }

    @Test
    fun `a skipped step is neutral and has no date`() {
        val p = pkg(
            PackageStatus.DELIVERED,
            listOf(line(100, PackageStatus.ORDER_PLACED), line(400, PackageStatus.DELIVERED))
        )
        val steps = AssistantStages.steps(p)
        assertEquals(listOf(StepState.REPORTED, StepState.SKIPPED, StepState.SKIPPED, StepState.CURRENT), steps.map { it.state })
        assertEquals(listOf(100L, null, null, 400L), steps.map { it.time })
        // A skipped shared step claims neither of its two meanings.
        assertEquals("Delivery", steps[2].label)
    }

    @Test
    fun `a line without a status does not make its step reported`() {
        val p = pkg(
            PackageStatus.IN_TRANSIT,
            listOf(line(100, null), line(200, PackageStatus.IN_TRANSIT))
        )
        assertEquals(listOf(StepState.SKIPPED, StepState.CURRENT, StepState.AHEAD, StepState.AHEAD), states(p))
        assertNull(AssistantStages.steps(p)[0].time)
    }

    @Test
    fun `a step reported earlier but not reached now is not marked`() {
        // Out for delivery was reported, then the package went back on the way.
        val p = pkg(
            PackageStatus.IN_TRANSIT,
            listOf(line(100, PackageStatus.OUT_FOR_DELIVERY), line(200, PackageStatus.IN_TRANSIT))
        )
        val steps = AssistantStages.steps(p)
        assertEquals(StepState.AHEAD, steps[2].state)
        assertNull(steps[2].time)
        assertEquals("Delivery", steps[2].label)
    }

    // --- shared step ---------------------------------------------------------

    @Test
    fun `the shared step label follows the report`() {
        val courier = pkg(PackageStatus.OUT_FOR_DELIVERY, listOf(line(1, PackageStatus.OUT_FOR_DELIVERY)))
        assertEquals("Out for delivery", AssistantStages.steps(courier)[2].label)
        assertEquals("Out for delivery", AssistantStages.label(courier))

        val pickup = pkg(PackageStatus.AWAITING_PICKUP, listOf(line(1, PackageStatus.AWAITING_PICKUP)))
        assertEquals("Ready for pickup", AssistantStages.steps(pickup)[2].label)
        assertEquals("Ready for pickup", AssistantStages.label(pickup))

        val before = pkg(PackageStatus.SHIPPED, listOf(line(1, PackageStatus.SHIPPED)))
        assertEquals("Delivery", AssistantStages.steps(before)[2].label)
    }

    @Test
    fun `a passed shared step keeps the wording of its newest report`() {
        val p = pkg(
            PackageStatus.DELIVERED,
            listOf(
                line(100, PackageStatus.OUT_FOR_DELIVERY),
                line(200, PackageStatus.AWAITING_PICKUP),
                line(300, PackageStatus.DELIVERED)
            )
        )
        val step = AssistantStages.steps(p)[2]
        assertEquals(StepState.REPORTED, step.state)
        assertEquals("Ready for pickup", step.label)
        assertEquals(100L, step.time)
    }

    // --- outside the line ----------------------------------------------------

    @Test
    fun `an exception is a problem and marks no step`() {
        val p = pkg(
            PackageStatus.EXCEPTION,
            listOf(line(100, PackageStatus.SHIPPED), line(200, PackageStatus.EXCEPTION))
        )
        assertTrue(AssistantStages.isProblem(p))
        assertEquals("Problem", AssistantStages.label(p))
        assertNull(AssistantStages.currentStage(p))
        assertTrue(AssistantStages.steps(p).all { it.state == StepState.AHEAD && it.time == null })
        assertNull(AssistantStages.sortStep(p))
    }

    @Test
    fun `nothing reported with a status is no status yet`() {
        val none = pkg(PackageStatus.ORDER_PLACED)
        assertEquals("No status yet", AssistantStages.label(none))
        assertNull(AssistantStages.currentStage(none))
        assertTrue(states(none).all { it == StepState.AHEAD })

        val textOnly = pkg(PackageStatus.ORDER_PLACED, listOf(line(100, null)))
        assertEquals("No status yet", AssistantStages.label(textOnly))
        assertTrue(states(textOnly).all { it == StepState.AHEAD })

        assertEquals("No status yet", AssistantStages.label(pkg(PackageStatus.UNKNOWN)))
        assertEquals("No status yet", AssistantStages.label(pkg(PackageStatus.NOT_YET_SENT)))
    }

    @Test
    fun `a reported order is ordered`() {
        val p = pkg(PackageStatus.ORDER_PLACED, listOf(line(100, PackageStatus.ORDER_PLACED)))
        assertEquals("Ordered", AssistantStages.label(p))
        assertEquals(listOf(StepState.CURRENT, StepState.AHEAD, StepState.AHEAD, StepState.AHEAD), states(p))
        assertEquals(100L, AssistantStages.steps(p)[0].time)
    }

    @Test
    fun `an older package without reported statuses shows its stored stage`() {
        val p = pkg(PackageStatus.AWAITING_PICKUP, listOf(line(100, null), line(200, null)))
        assertEquals("Ready for pickup", AssistantStages.label(p))
        val steps = AssistantStages.steps(p)
        assertEquals(listOf(StepState.SKIPPED, StepState.SKIPPED, StepState.CURRENT, StepState.AHEAD), steps.map { it.state })
        assertTrue(steps.all { it.time == null })

        val delivered = pkg(PackageStatus.DELIVERED)
        assertEquals("Delivered", AssistantStages.label(delivered))
        assertEquals(StepState.CURRENT, AssistantStages.steps(delivered)[3].state)
    }

    @Test
    fun `an unknown status name on a line is ignored`() {
        val odd = line(100, null).copy(reportedStatus = "TELEPORTED")
        assertEquals("No status yet", AssistantStages.label(pkg(PackageStatus.ORDER_PLACED, listOf(odd))))
    }

    // --- carrier takes over ---------------------------------------------------

    @Test
    fun `the simple steps apply only until the carrier has events`() {
        val lines = listOf(line(100, PackageStatus.SHIPPED))
        val waiting = pkg(PackageStatus.SHIPPED, lines)
        assertTrue(AssistantStages.applies(waiting))
        assertEquals("On the way", AssistantStages.statusLabel(waiting))
        assertEquals(PackageStatus.IN_TRANSIT.stepIndex, AssistantStages.sortStep(waiting))

        val tracked = pkg(PackageStatus.CUSTOMS_IMPORT, lines, events = listOf(carrierEvent(500)))
        assertFalse(AssistantStages.applies(tracked))
        assertEquals("Import Customs", AssistantStages.statusLabel(tracked))
        assertNull(AssistantStages.sortStep(tracked))
    }

    @Test
    fun `packages the assistant did not add keep the carrier wording`() {
        val p = pkg(PackageStatus.ORDER_PLACED, fromAssistant = false)
        assertFalse(AssistantStages.applies(p))
        assertEquals("Order Placed", AssistantStages.statusLabel(p))
        assertNull(AssistantStages.sortStep(p))
    }

    @Test
    fun `sort step keeps every on the way package together`() {
        fun step(status: PackageStatus) = AssistantStages.sortStep(pkg(status, listOf(line(1, status))))
        assertEquals(0, step(PackageStatus.ORDER_PLACED))
        assertEquals(step(PackageStatus.SHIPPED), step(PackageStatus.ARRIVING))
        assertEquals(step(PackageStatus.OUT_FOR_DELIVERY), step(PackageStatus.AWAITING_PICKUP))
        assertEquals(6, step(PackageStatus.DELIVERED))
        assertNull(AssistantStages.sortStep(pkg(PackageStatus.ORDER_PLACED)))
    }

    @Test
    fun `a package moved to received by hand shows delivered`() {
        for (status in PackageStatus.entries) {
            val p = pkg(status, listOf(line(1, status))).copy(isReceived = true)
            assertEquals("Delivered", AssistantStages.statusLabel(p))
            assertEquals(AssistantStage.DELIVERED, AssistantStages.currentStage(p))
            assertFalse(AssistantStages.isProblem(p))
        }
        // The carrier wording too.
        assertEquals("Delivered", AssistantStages.statusLabel(pkg(PackageStatus.IN_TRANSIT, fromAssistant = false).copy(isReceived = true)))
    }
}
