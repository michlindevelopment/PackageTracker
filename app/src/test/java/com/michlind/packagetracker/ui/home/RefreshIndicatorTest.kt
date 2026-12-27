package com.michlind.packagetracker.ui.home

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshIndicatorTest {

    private fun pkg(
        tracking: String = "",
        status: PackageStatus = PackageStatus.ORDER_PLACED,
        received: Boolean = false
    ) = TrackedPackage(
        id = 1, trackingNumber = tracking, name = "Wipers", photoUri = null, status = status,
        statusDescription = "", lastEvent = null, events = emptyList(), lastUpdated = 0L, isReceived = received,
        createdAt = 0L, estimatedDeliveryTime = null, daysInTransit = null, originCountry = null, destCountry = null,
        externalOrderId = "assistant:shop:1"
    )

    @Test
    fun `a package with a tracking number animates while that number is looked up`() {
        val tracked = listOf(pkg(tracking = "LP1", status = PackageStatus.IN_TRANSIT))
        assertTrue(RefreshIndicator.shows("LP1", tracked, setOf("LP1", "LP2"), syncingUntracked = false))
        assertFalse(RefreshIndicator.shows("LP1", tracked, setOf("LP2"), syncingUntracked = true))
        assertFalse(RefreshIndicator.shows("LP1", tracked, emptySet(), syncingUntracked = true))
    }

    @Test
    fun `an ordered package without a tracking number animates for as long as the sync runs`() {
        val ordered = listOf(pkg())
        // Whatever key the list gives a group without a number.
        for (key in listOf("", "id:1")) {
            assertTrue(RefreshIndicator.shows(key, ordered, setOf("LP1"), syncingUntracked = true))
            assertTrue(RefreshIndicator.shows(key, ordered, emptySet(), syncingUntracked = true))
        }
    }

    @Test
    fun `it stops when the sync ends or fails`() {
        assertFalse(RefreshIndicator.shows("", listOf(pkg()), emptySet(), syncingUntracked = false))
        assertFalse(RefreshIndicator.shows("id:1", listOf(pkg()), setOf("LP1"), syncingUntracked = false))
    }

    @Test
    fun `every status of a package without a number takes part`() {
        for (status in PackageStatus.entries - PackageStatus.NOT_YET_SENT) {
            assertTrue(status.name, RefreshIndicator.shows("", listOf(pkg(status = status)), emptySet(), syncingUntracked = true))
        }
    }

    @Test
    fun `received packages and orders that were not sent yet never animate`() {
        assertFalse(RefreshIndicator.shows("", listOf(pkg(received = true)), emptySet(), syncingUntracked = true))
        assertFalse(
            RefreshIndicator.shows("", listOf(pkg(status = PackageStatus.NOT_YET_SENT)), emptySet(), syncingUntracked = true)
        )
    }

    @Test
    fun `an empty key never matches by accident`() {
        assertFalse(RefreshIndicator.shows("", listOf(pkg(received = true)), setOf(""), syncingUntracked = false))
    }
}
