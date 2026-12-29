package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage

/** The simple steps of a package the user's assistant added. */
enum class AssistantStage { ORDERED, ON_THE_WAY, DELIVERY, DELIVERED }

/**
 * How the status of a package the user's assistant added is shown while the
 * carrier has no events of its own for it. Such a package usually comes from
 * a local shop, so the carrier steps (export customs, flight, import customs)
 * mean nothing for it. It gets four plain steps instead, plus "Problem" and
 * "No status yet" outside the line.
 *
 * Only the wording and the stepper change: the stored [PackageStatus] is the
 * same one every other package uses. Once the carrier returns events, the
 * package is shown like any other.
 */
object AssistantStages {

    const val LABEL_ORDERED = "Ordered"
    const val LABEL_ON_THE_WAY = "On the way"
    const val LABEL_DELIVERY = "Delivery"
    const val LABEL_OUT_FOR_DELIVERY = "Out for delivery"
    const val LABEL_READY_FOR_PICKUP = "Ready for pickup"
    const val LABEL_DELIVERED = "Delivered"
    const val LABEL_PROBLEM = "Problem"
    const val LABEL_NO_STATUS = "No status yet"

    enum class StepState {
        /** Passed, and the assistant reported it. */
        REPORTED,
        /** Where the package is now. */
        CURRENT,
        /** Passed, but nobody reported it: show it neutral, with no date. */
        SKIPPED,
        /** Not reached yet. */
        AHEAD
    }

    data class Step(
        val stage: AssistantStage,
        val label: String,
        val state: StepState,
        /** Time of the report behind this step (epoch ms); null when nothing was reported for it. */
        val time: Long? = null
    )

    /** True while the package is shown with the simple steps. */
    fun applies(pkg: TrackedPackage): Boolean = pkg.isFromAssistant && pkg.events.isEmpty()

    /** The step a stored status belongs to; null for a status that is not on the line. */
    fun stageOf(status: PackageStatus): AssistantStage? = when (status) {
        PackageStatus.ORDER_PLACED -> AssistantStage.ORDERED
        PackageStatus.SHIPPED,
        PackageStatus.IN_TRANSIT,
        PackageStatus.IN_FLIGHT,
        PackageStatus.CUSTOMS_EXPORT,
        PackageStatus.CUSTOMS_IMPORT,
        PackageStatus.CUSTOMS,
        PackageStatus.ARRIVING -> AssistantStage.ON_THE_WAY
        PackageStatus.OUT_FOR_DELIVERY,
        PackageStatus.AWAITING_PICKUP -> AssistantStage.DELIVERY
        PackageStatus.DELIVERED -> AssistantStage.DELIVERED
        PackageStatus.NOT_YET_SENT,
        PackageStatus.EXCEPTION,
        PackageStatus.UNKNOWN -> null
    }

    fun isProblem(pkg: TrackedPackage): Boolean = pkg.shownStatus == PackageStatus.EXCEPTION

    /**
     * The step the package is on now. Null for "Problem" and for "No status
     * yet". When no report carried a status, "Ordered" is only the default a
     * new package starts with, so it does not count; a later step does, since
     * it was stored by a version that did not keep the status with each report.
     */
    fun currentStage(pkg: TrackedPackage): AssistantStage? {
        val stage = stageOf(pkg.shownStatus) ?: return null
        if (stage == AssistantStage.ORDERED && reports(pkg).isEmpty()) return null
        return stage
    }

    /** The status text of a package [applies] is true for. */
    fun label(pkg: TrackedPackage): String = when {
        isProblem(pkg) -> LABEL_PROBLEM
        else -> when (currentStage(pkg)) {
            null -> LABEL_NO_STATUS
            AssistantStage.ORDERED -> LABEL_ORDERED
            AssistantStage.ON_THE_WAY -> LABEL_ON_THE_WAY
            AssistantStage.DELIVERY -> deliveryLabel(pkg.shownStatus)
            AssistantStage.DELIVERED -> LABEL_DELIVERED
        }
    }

    /** The status text of any package: the simple one when [applies], else the carrier's. */
    fun statusLabel(pkg: TrackedPackage): String =
        if (applies(pkg)) label(pkg) else pkg.shownStatus.displayName

    /**
     * Place of the package in the home list's "closest to delivery" order, on
     * the same 0..6 scale as [PackageStatus.stepIndex], so every "On the way"
     * package sorts together. Null when the simple steps do not apply or the
     * package is on none of them.
     */
    fun sortStep(pkg: TrackedPackage): Int? {
        if (!applies(pkg) || isProblem(pkg)) return null
        return when (currentStage(pkg)) {
            null -> null
            AssistantStage.ORDERED -> PackageStatus.ORDER_PLACED.stepIndex
            AssistantStage.ON_THE_WAY -> PackageStatus.IN_TRANSIT.stepIndex
            AssistantStage.DELIVERY -> PackageStatus.OUT_FOR_DELIVERY.stepIndex
            AssistantStage.DELIVERED -> PackageStatus.DELIVERED.stepIndex
        }
    }

    /**
     * The four steps in order. With "Problem" or "No status yet" none of them
     * is marked: every step is [StepState.AHEAD].
     */
    fun steps(pkg: TrackedPackage): List<Step> {
        val current = if (isProblem(pkg)) null else currentStage(pkg)
        val reports = reports(pkg)
        return AssistantStage.entries.map { stage ->
            // Oldest report of this step: when the package got there.
            val first = reports.filter { stageOf(it.status) == stage }.minByOrNull { it.time }
            val state = when {
                current == null || stage > current -> StepState.AHEAD
                stage == current -> StepState.CURRENT
                first != null -> StepState.REPORTED
                else -> StepState.SKIPPED
            }
            val marked = state == StepState.CURRENT || state == StepState.REPORTED
            Step(
                stage = stage,
                label = when (stage) {
                    AssistantStage.ORDERED -> LABEL_ORDERED
                    AssistantStage.ON_THE_WAY -> LABEL_ON_THE_WAY
                    AssistantStage.DELIVERY -> when (state) {
                        StepState.CURRENT -> deliveryLabel(pkg.shownStatus)
                        // Newest report of the shared step says which of the two it was.
                        StepState.REPORTED -> reports
                            .filter { stageOf(it.status) == stage }
                            .maxByOrNull { it.time }
                            ?.let { deliveryLabel(it.status) }
                            ?: LABEL_DELIVERY
                        else -> LABEL_DELIVERY
                    }
                    AssistantStage.DELIVERED -> LABEL_DELIVERED
                },
                state = state,
                time = if (marked) first?.time else null
            )
        }
    }

    private fun deliveryLabel(status: PackageStatus): String = when (status) {
        PackageStatus.OUT_FOR_DELIVERY -> LABEL_OUT_FOR_DELIVERY
        PackageStatus.AWAITING_PICKUP -> LABEL_READY_FOR_PICKUP
        else -> LABEL_DELIVERY
    }

    private data class Report(val status: PackageStatus, val time: Long)

    /** The assistant's lines that came with a status the app knows. */
    private fun reports(pkg: TrackedPackage): List<Report> =
        pkg.assistantEvents.mapNotNull { event ->
            val status = event.reportedStatus
                ?.let { name -> runCatching { PackageStatus.valueOf(name) }.getOrNull() }
                ?: return@mapNotNull null
            Report(status, event.time)
        }
}
