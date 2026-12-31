package com.michlind.packagetracker.domain

import com.michlind.packagetracker.domain.cloudsync.AssistantPackages
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.util.StatusMapper

/**
 * Decides when to remind the user of a parcel that waits at the pickup point,
 * before it is sent back. Pure Kotlin, covered by unit tests.
 */
object PickupReminder {

    /** A reminder after this many days of waiting, and one more after the second. */
    val REMIND_AFTER_DAYS = listOf(3, 7)

    /** Reminders come between these hours, not in the middle of the night. */
    val HOURS = 9..20

    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** @param reminded how many of [REMIND_AFTER_DAYS] are done for this package. */
    data class Waiting(val sinceMs: Long, val reminded: Int = 0)

    /** One reminder; [packages] are the ones combined in the same parcel. */
    data class Due(val packages: List<TrackedPackage>, val days: Int)

    data class Plan(val waiting: Map<Long, Waiting>, val due: List<Due>)

    /**
     * @param known what the previous run returned, by package id. Packages that
     * no longer wait are dropped from it, so a later wait starts afresh.
     */
    fun plan(packages: List<TrackedPackage>, known: Map<Long, Waiting>, nowMs: Long): Plan {
        val waiting = mutableMapOf<Long, Waiting>()
        val due = mutableListOf<Pair<TrackedPackage, Int>>()
        for (pkg in packages) {
            if (pkg.isReceived || pkg.status != PackageStatus.AWAITING_PICKUP) continue
            val before = known[pkg.id] ?: Waiting(arrivedAt(pkg)?.takeIf { it < nowMs } ?: nowMs)
            val days = ((nowMs - before.sinceMs) / DAY_MS).toInt()
            val passed = REMIND_AFTER_DAYS.count { days >= it }
            if (passed > before.reminded) due += pkg to days
            waiting[pkg.id] = before.copy(reminded = maxOf(passed, before.reminded))
        }
        val parcels = due.groupBy { (pkg, _) -> pkg.trackingNumber.ifBlank { "id:${pkg.id}" } }.values
        return Plan(waiting, parcels.map { parcel -> Due(parcel.map { it.first }, parcel.maxOf { it.second }) })
    }

    // When it got to the pickup point, if the carrier or the assistant said so.
    // A courier's SMS leaves no event; then the wait counts from the first run
    // that sees it.
    private fun arrivedAt(pkg: TrackedPackage): Long? {
        val carrier = pkg.events.filter { StatusMapper.mapActionCode(it.actionCode) == PackageStatus.AWAITING_PICKUP }
        val assistant = pkg.assistantEvents.filter {
            it.reportedTimeKnown && AssistantPackages.reportedStatus(it) == PackageStatus.AWAITING_PICKUP
        }
        return (carrier + assistant).map { it.time }.filter { it > 0 }.minOrNull()
    }
}
