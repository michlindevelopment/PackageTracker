package com.michlind.packagetracker.domain

import com.michlind.packagetracker.domain.PickupReminder.Waiting
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.ui.preview.sampleEvent
import com.michlind.packagetracker.ui.preview.samplePackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PickupReminderTest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun waiting(id: Long = 1, tracking: String = "T$id") = samplePackage(
        id = id, trackingNumber = tracking, status = PackageStatus.AWAITING_PICKUP, lastEvent = null
    )

    @Test
    fun `reminds after three and seven days, once each`() {
        val pkg = listOf(waiting())
        var known = PickupReminder.plan(pkg, emptyMap(), now).waiting
        assertEquals(mapOf(1L to Waiting(now)), known)
        val days = mutableListOf<Int>()
        for (hour in 1..(20 * 24)) {
            val plan = PickupReminder.plan(pkg, known, now + hour * 60L * 60 * 1000)
            known = plan.waiting
            days += plan.due.map { it.days }
        }
        assertEquals(listOf(3, 7), days)
    }

    @Test
    fun `the wait counts from the event that says it arrived`() {
        val carrier = waiting(1).copy(
            events = listOf(
                sampleEvent().copy(time = now - 4 * day, actionCode = "GSTA_INFORM_BUYER"),
                sampleEvent().copy(time = now - 9 * day, actionCode = "GTMS_ACCEPT")
            )
        )
        val assistant = waiting(2).copy(
            assistantEvents = listOf(
                sampleEvent().copy(time = now - 5 * day, reportedStatus = "AWAITING_PICKUP", reportedTimeKnown = true)
            )
        )
        assertEquals(listOf(4, 5), PickupReminder.plan(listOf(carrier, assistant), emptyMap(), now).due.map { it.days })
    }

    @Test
    fun `a long wait found late gives one reminder, not two`() {
        val known = mapOf(1L to Waiting(now - 12 * day))
        val plan = PickupReminder.plan(listOf(waiting()), known, now)
        assertEquals(1, plan.due.size)
        assertEquals(2, plan.waiting.getValue(1).reminded)
    }

    @Test
    fun `only packages that still wait, and a new wait starts afresh`() {
        val known = mapOf(1L to Waiting(now - 5 * day), 2L to Waiting(now - 5 * day))
        val plan = PickupReminder.plan(
            listOf(waiting(1).copy(isReceived = true), waiting(2).copy(status = PackageStatus.DELIVERED)), known, now
        )
        assertTrue(plan.due.isEmpty())
        assertTrue(plan.waiting.isEmpty())
    }

    @Test
    fun `packages combined in one parcel give one reminder`() {
        val known = (1L..3L).associateWith { Waiting(now - 3 * day) }
        val plan = PickupReminder.plan(listOf(waiting(1, "SAME"), waiting(2, "SAME"), waiting(3, "")), known, now)
        assertEquals(listOf(listOf(1L, 2L), listOf(3L)), plan.due.map { due -> due.packages.map { it.id } })
    }
}
