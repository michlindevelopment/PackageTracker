package com.michlind.packagetracker.domain

import com.michlind.packagetracker.domain.BuyerProtection.Ends
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.ui.preview.samplePackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuyerProtectionTest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun order(id: Long, external: String? = "ali:$id") = samplePackage(
        id = id, trackingNumber = "T$id", status = PackageStatus.IN_TRANSIT, lastEvent = null
    ).copy(externalOrderId = external)

    @Test
    fun `reminds once, in the last five days`() {
        var known = mapOf("1" to Ends(now + 8 * day))
        val at = mutableListOf<Long>()
        for (hour in 0..(12 * 24)) {
            val t = now + hour * 60L * 60 * 1000
            val plan = BuyerProtection.plan(listOf(order(1)), known, t)
            known = plan.known
            if (plan.due.isNotEmpty()) at += (plan.due.single().atMs - t) / day
        }
        assertEquals(listOf(5L), at)
    }

    @Test
    fun `an extended date gets its own reminder, the same date does not`() {
        val reminded = mapOf("1" to Ends(now + day, reminded = true))
        assertEquals(reminded, BuyerProtection.withDate(reminded, "1", now + day))
        assertEquals(reminded, BuyerProtection.withDate(reminded, "1", 0))
        assertEquals(mapOf("1" to Ends(now + 20 * day)), BuyerProtection.withDate(reminded, "1", now + 20 * day))
    }

    @Test
    fun `received, other stores and past dates give no reminder`() {
        val known = (1L..4L).associate { "$it" to Ends(now + day) } + ("5" to Ends(now - day))
        val plan = BuyerProtection.plan(
            listOf(order(1).copy(isReceived = true), order(2, "assistant:2"), order(3, null), order(4, "ali-edited:4"), order(5)),
            known, now
        )
        assertEquals(listOf(4L), plan.due.map { it.pkg.id })
        assertEquals(setOf("4", "5"), plan.known.keys)
    }

    @Test
    fun `the import reads a date again only when it is close`() {
        val known = mapOf("far" to Ends(now + 30 * day), "close" to Ends(now + 4 * day), "past" to Ends(now - day))
        assertEquals(setOf("far", "past"), BuyerProtection.settled(known, now))
        assertTrue(BuyerProtection.settled(emptyMap(), now).isEmpty())
    }
}
