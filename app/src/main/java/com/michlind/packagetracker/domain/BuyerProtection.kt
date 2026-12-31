package com.michlind.packagetracker.domain

import com.michlind.packagetracker.domain.model.ALI_EDITED_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.ALI_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.TrackedPackage

/**
 * AliExpress promises a refund for an order that has not arrived by a date it
 * shows on the order's page. Decides when to remind the user of that date.
 * Pure Kotlin, covered by unit tests.
 */
object BuyerProtection {

    /** The reminder comes when this many days, or fewer, are left. */
    const val REMIND_DAYS = 5

    /** From this many days before the end, every import reads the date again: it can be extended. */
    const val RECHECK_DAYS = 10

    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** @param reminded the user was already told about exactly this date. */
    data class Ends(val atMs: Long, val reminded: Boolean = false)

    data class Due(val pkg: TrackedPackage, val atMs: Long)

    data class Plan(val known: Map<String, Ends>, val due: List<Due>)

    /** The AliExpress order number of a package the import added, or null. */
    fun orderId(pkg: TrackedPackage): String? {
        val id = pkg.externalOrderId ?: return null
        return listOf(ALI_ORDER_PREFIX, ALI_EDITED_ORDER_PREFIX).firstOrNull { id.startsWith(it) }?.let { id.removePrefix(it) }
    }

    /** A date read from an order's page. A changed date gets its own reminder. */
    fun withDate(known: Map<String, Ends>, orderId: String, atMs: Long): Map<String, Ends> =
        if (atMs <= 0 || known[orderId]?.atMs == atMs) known else known + (orderId to Ends(atMs))

    /** Orders whose page the import need not open: their date is known and not close. */
    fun settled(known: Map<String, Ends>, nowMs: Long): Set<String> =
        known.filterValues { it.atMs > nowMs + RECHECK_DAYS * DAY_MS || it.atMs < nowMs }.keys

    /** @param packages the ones that were not received; dates of other orders are dropped. */
    fun plan(packages: List<TrackedPackage>, known: Map<String, Ends>, nowMs: Long): Plan {
        val open = packages.filterNot { it.isReceived }.mapNotNull { pkg -> orderId(pkg)?.let { it to pkg } }.toMap()
        val kept = known.filterKeys { it in open }
        val due = kept.filterValues { !it.reminded && it.atMs > nowMs && it.atMs - nowMs <= REMIND_DAYS * DAY_MS }
        return Plan(
            known = kept.mapValues { (id, ends) -> if (id in due) ends.copy(reminded = true) else ends },
            due = due.map { (id, ends) -> Due(open.getValue(id), ends.atMs) }
        )
    }
}
