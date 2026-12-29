package com.michlind.packagetracker.ui.home

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage

/**
 * Which cards show the "being synced" animation on their status badge.
 *
 * A package with a tracking number animates while the carrier is asked about
 * that number. A package without one (typically one the assistant added that
 * was only ordered so far) has nothing to look up, but it still takes part in
 * the sync: its updates arrive with the assistant's requests. It animates for
 * as long as that sync runs. Received packages and orders that were not sent
 * yet never animate.
 */
object RefreshIndicator {
    fun shows(
        trackingNumber: String,
        packages: List<TrackedPackage>,
        refreshingTrackingNumbers: Set<String>,
        syncingUntracked: Boolean
    ): Boolean =
        (trackingNumber.isNotBlank() && trackingNumber in refreshingTrackingNumbers &&
            packages.any { !it.isReceived }) ||
            (syncingUntracked && packages.any(::takesPartWithoutNumber))

    private fun takesPartWithoutNumber(pkg: TrackedPackage): Boolean =
        pkg.trackingNumber.isBlank() && !pkg.isReceived && pkg.status != PackageStatus.NOT_YET_SENT
}
