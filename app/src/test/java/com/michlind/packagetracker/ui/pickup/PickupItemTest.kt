package com.michlind.packagetracker.ui.pickup

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingSms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PickupItemTest {

    private fun pkg(
        id: Long,
        name: String,
        tn: String,
        status: PackageStatus = PackageStatus.AWAITING_PICKUP,
        localTn: String? = null,
        lastUpdated: Long = 0L
    ) = TrackedPackage(
        id = id,
        trackingNumber = tn,
        name = name,
        photoUri = null,
        status = status,
        statusDescription = "",
        lastEvent = null,
        events = emptyList(),
        lastUpdated = lastUpdated,
        isReceived = false,
        createdAt = 0L,
        estimatedDeliveryTime = null,
        daysInTransit = null,
        originCountry = null,
        destCountry = null,
        localTrackingNumber = localTn
    )

    private fun sms(id: Long, tn: String, body: String, time: Long) =
        TrackingSms(id = id, trackingNumber = tn, smsId = id, sender = "Post", body = body, timestamp = time)

    @Test
    fun keepsOnlyAwaitingPickup() {
        val items = buildPickupItems(
            listOf(
                pkg(1, "Cable", "A1"),
                pkg(2, "Lamp", "B2", status = PackageStatus.IN_TRANSIT)
            ),
            emptyList()
        )
        assertEquals(listOf("Cable"), items.map { it.name })
    }

    @Test
    fun picksNewestSmsIncludingLocalCourierNumber() {
        val items = buildPickupItems(
            listOf(pkg(1, "Cable", "A1", localTn = "LOCAL9")),
            listOf(
                sms(1, "A1", "old", 100),
                sms(2, "LOCAL9", "code 1234", 300),
                sms(3, "OTHER", "not mine", 900)
            )
        )
        assertEquals("code 1234", items.single().lastSms?.body)
    }

    @Test
    fun combinedPackagesShareOneRow() {
        val items = buildPickupItems(
            listOf(pkg(1, "Lamp", "A1"), pkg(2, "Cable", "A1")),
            emptyList()
        )
        assertEquals("Cable, Lamp", items.single().name)
        assertNull(items.single().lastSms)
    }

    @Test
    fun newestSmsFirstThenPackagesWithoutSms() {
        val items = buildPickupItems(
            listOf(
                pkg(1, "NoSms", "A1", lastUpdated = 999),
                pkg(2, "Older", "B2"),
                pkg(3, "Newer", "C3")
            ),
            listOf(sms(1, "B2", "b", 100), sms(2, "C3", "c", 200))
        )
        assertEquals(listOf("Newer", "Older", "NoSms"), items.map { it.name })
    }

    @Test
    fun shareTextForOneAndForAll() {
        val items = buildPickupItems(
            listOf(pkg(1, "Cable", "A1"), pkg(2, "Lamp", "B2")),
            listOf(sms(1, "A1", "Pickup code 1234", 100))
        )
        assertEquals("*Cable*\nPickup code 1234", items[0].shareText())
        assertEquals("*Lamp*\nTracking: B2", items[1].shareText())
        assertEquals(
            "Packages awaiting pickup (2)\n\n*Cable*\nPickup code 1234\n\n*Lamp*\nTracking: B2",
            items.shareText()
        )
    }
}
