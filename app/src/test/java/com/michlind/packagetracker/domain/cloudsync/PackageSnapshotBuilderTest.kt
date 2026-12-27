package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.DestCarrierInfo
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageSnapshotBuilderTest {

    // 2026-12-27T09:00:00Z
    private val now = 1_798_362_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun pkg(
        id: Long = 1,
        name: String = "Phone case",
        trackingNumber: String = "LP123",
        status: PackageStatus = PackageStatus.IN_TRANSIT,
        isReceived: Boolean = false,
        receivedAt: Long = 0L,
        lastUpdated: Long = now - 1000,
        externalOrderId: String? = null,
        localTrackingNumber: String? = null,
        lastEvent: TrackingEvent? = null,
        destCarrier: DestCarrierInfo? = null,
        estimatedDeliveryTime: Long? = null,
        daysInTransit: String? = null,
        progressRate: Float? = null,
        priceAmount: Double? = null,
        priceCurrency: String? = null,
        storeName: String? = null,
        itemCount: Int = 1
    ) = TrackedPackage(
        id = id,
        trackingNumber = trackingNumber,
        name = name,
        photoUri = "file:///photos/secret.jpg",
        status = status,
        statusDescription = "",
        lastEvent = lastEvent,
        events = listOfNotNull(lastEvent),
        lastUpdated = lastUpdated,
        isReceived = isReceived,
        createdAt = now - 10 * day,
        estimatedDeliveryTime = estimatedDeliveryTime,
        daysInTransit = daysInTransit,
        originCountry = "Mainland China",
        destCountry = "Israel",
        externalOrderId = externalOrderId,
        progressRate = progressRate,
        destCarrier = destCarrier,
        localTrackingNumber = localTrackingNumber,
        rawApiJson = "{\"raw\":true}",
        itemCount = itemCount,
        receivedAt = receivedAt,
        priceAmount = priceAmount,
        priceCurrency = priceCurrency,
        storeName = storeName
    )

    private fun event(description: String, time: Long = now - 3600_000) = TrackingEvent(
        time = time,
        timeStr = "",
        description = description,
        standardDescription = "standard",
        actionCode = "X",
        groupDescription = null
    )

    @Suppress("UNCHECKED_CAST")
    private fun packagesOf(snapshot: Map<String, Any>) = snapshot["packages"] as List<Map<String, Any>>

    @Test
    fun headerFields() {
        val snapshot = PackageSnapshotBuilder.build(listOf(pkg()), now, "1.4.5")
        assertEquals(1, snapshot["v"])
        assertEquals("2026-12-27T09:00:00Z", snapshot["generated_at"])
        assertEquals("1.4.5", snapshot["app_version"])
        assertEquals(false, snapshot["truncated"])
    }

    @Test
    fun fullPackageIsMapped() {
        val p = pkg(
            id = 42,
            externalOrderId = "ali:1123772285666282",
            localTrackingNumber = "IL-998877",
            lastEvent = event("Arrived at the sorting centre"),
            destCarrier = DestCarrierInfo("Israel Post", "*2237", "https://israelpost.co.il", "x@y.z"),
            estimatedDeliveryTime = now + 3 * day,
            daysInTransit = "13 days",
            progressRate = 0.756f,
            priceAmount = 108.4,
            priceCurrency = "₪",
            storeName = "Gadget Store",
            itemCount = 3
        )
        val map = PackageSnapshotBuilder.toMap(p)
        assertEquals("42", map["id"])
        assertEquals("Phone case", map["name"])
        assertEquals("LP123", map["tracking"])
        assertEquals("IL-998877", map["local_tracking"])
        assertEquals("aliexpress", map["source"])
        assertEquals("1123772285666282", map["order_id"])
        assertEquals("https://www.aliexpress.com/p/order/detail.html?orderId=1123772285666282", map["url"])
        assertEquals("Gadget Store", map["store"])
        assertEquals(108.4, map["price"])
        assertEquals("₪", map["currency"])
        assertEquals(3, map["items"])
        assertEquals("IN_TRANSIT", map["status"])
        assertEquals("Arrived at the sorting centre", map["last_event"])
        assertEquals("2026-12-27T08:00:00Z", map["last_event_at"])
        assertEquals("2026-12-30", map["eta"])
        assertEquals(13, map["days_in_transit"])
        assertEquals(0.76, map["progress"])
        assertEquals("Mainland China", map["origin"])
        assertEquals("Israel", map["destination"])
        assertEquals(
            mapOf("name" to "Israel Post", "phone" to "*2237", "site" to "https://israelpost.co.il"),
            map["courier"]
        )
        assertEquals("2026-12-17T09:00:00Z", map["created_at"])
        assertEquals(false, map["received"])
        assertFalse(map.containsKey("received_at"))
    }

    @Test
    fun nullAndBlankFieldsAreOmitted() {
        val map = PackageSnapshotBuilder.toMap(pkg(trackingNumber = "", localTrackingNumber = "  "))
        listOf(
            "tracking", "local_tracking", "order_id", "url", "store", "price", "currency",
            "last_event", "last_event_at", "eta", "days_in_transit", "progress", "courier"
        ).forEach { assertFalse("$it should be omitted", map.containsKey(it)) }
        assertEquals("manual", map["source"])
    }

    @Test
    fun photosTimelineAndRawResponseNeverLeave() {
        val map = PackageSnapshotBuilder.toMap(pkg(lastEvent = event("x")))
        val text = map.toString()
        assertFalse(text.contains("secret.jpg"))
        assertFalse(text.contains("raw"))
        assertFalse(map.containsKey("events"))
    }

    @Test
    fun sourceFollowsTheOrderLink() {
        assertEquals("aliexpress", PackageSnapshotBuilder.toMap(pkg(externalOrderId = "ali:5"))["source"])
        val edited = PackageSnapshotBuilder.toMap(pkg(externalOrderId = "ali-edited:5"))
        assertEquals("aliexpress", edited["source"])
        assertEquals("5", edited["order_id"])
        val manual = PackageSnapshotBuilder.toMap(pkg(externalOrderId = null))
        assertEquals("manual", manual["source"])
        assertNull(manual["order_id"])
    }

    @Test
    fun assistantPackagesAreMarkedWithTheirKey() {
        val map = PackageSnapshotBuilder.toMap(
            pkg(externalOrderId = "assistant:shop:112-1").copy(orderNumber = "112-1")
        )
        assertEquals("assistant", map["source"])
        assertEquals("shop:112-1", map["source_key"])
        assertEquals("112-1", map["order_id"])
        val manual = PackageSnapshotBuilder.toMap(pkg(externalOrderId = null))
        assertFalse(manual.containsKey("source_key"))
    }

    @Test
    fun lastEventIsCutTo120Characters() {
        val map = PackageSnapshotBuilder.toMap(pkg(lastEvent = event("a".repeat(300))))
        assertEquals(120, (map["last_event"] as String).length)
    }

    @Test
    fun onlyRecentlyReceivedPackagesAreIncluded() {
        val snapshot = PackageSnapshotBuilder.build(
            listOf(
                pkg(id = 1),
                pkg(id = 2, status = PackageStatus.NOT_YET_SENT, trackingNumber = ""),
                pkg(id = 3, isReceived = true, receivedAt = now - 2 * day),
                pkg(id = 4, isReceived = true, receivedAt = now - 15 * day),
                // Received before receivedAt was recorded: lastUpdated decides.
                pkg(id = 5, isReceived = true, receivedAt = 0L, lastUpdated = now - 3 * day),
                pkg(id = 6, isReceived = true, receivedAt = 0L, lastUpdated = now - 30 * day)
            ),
            now,
            "1.0"
        )
        assertEquals(listOf("1", "2", "3", "5"), packagesOf(snapshot).map { it["id"] }.sortedBy { it as String })
        val received = packagesOf(snapshot).first { it["id"] == "3" }
        assertEquals(true, received["received"])
        assertEquals("2026-12-25T09:00:00Z", received["received_at"])
    }

    @Test
    fun counts() {
        val snapshot = PackageSnapshotBuilder.build(
            listOf(
                pkg(id = 1),
                pkg(id = 2, status = PackageStatus.AWAITING_PICKUP),
                pkg(id = 3, status = PackageStatus.NOT_YET_SENT),
                pkg(id = 4, isReceived = true, receivedAt = now - day),
                pkg(id = 5, isReceived = true, receivedAt = now - 20 * day)
            ),
            now,
            "1.0"
        )
        assertEquals(
            mapOf("active" to 3, "awaiting_pickup" to 1, "received_recent" to 1),
            snapshot["counts"]
        )
    }

    @Test
    fun oversizedSnapshotDropsOldestReceivedFirstAndKeepsActive() {
        val packages = listOf(pkg(id = 1), pkg(id = 2)) +
            (10L..19L).map { pkg(id = it, isReceived = true, receivedAt = now - (it - 9) * 3600_000) }
        val onePackage = PackageSnapshotBuilder.estimateSize(PackageSnapshotBuilder.toMap(packages[0]))
        // Room for the two active packages and roughly three received ones.
        val snapshot = PackageSnapshotBuilder.build(packages, now, "1.0", maxBytes = onePackage * 5 + 100)

        assertEquals(true, snapshot["truncated"])
        val ids = packagesOf(snapshot).map { it["id"] as String }
        assertTrue(ids.containsAll(listOf("1", "2")))
        val receivedIds = ids - listOf("1", "2")
        assertTrue(receivedIds.isNotEmpty() && receivedIds.size < 10)
        // id 10 was received most recently, so the survivors are the lowest ids.
        assertEquals((10 until 10 + receivedIds.size).map { it.toString() }, receivedIds)
    }

    @Test
    fun activePackagesAreNeverDroppedForSize() {
        val snapshot = PackageSnapshotBuilder.build(listOf(pkg(id = 1), pkg(id = 2)), now, "1.0", maxBytes = 10)
        assertEquals(2, packagesOf(snapshot).size)
        assertEquals(false, snapshot["truncated"])
    }

    @Test
    fun sizeEstimateCountsUtf8Bytes() {
        assertEquals(4, PackageSnapshotBuilder.estimateSize("abc"))
        assertEquals(3 + 1 + 3 + 1, PackageSnapshotBuilder.estimateSize(mapOf("key" to "₪")))
        assertEquals(8 + 1, PackageSnapshotBuilder.estimateSize(listOf(1, true)))
    }

    @Test
    fun `the summary says whether a package has a photo, never which`() {
        val withPhoto = PackageSnapshotBuilder.toMap(pkg())
        assertEquals(true, withPhoto["has_photo"])
        assertTrue(withPhoto.values.none { it.toString().contains("secret.jpg") })

        assertEquals(false, PackageSnapshotBuilder.toMap(pkg().copy(photoUri = null))["has_photo"])
        assertEquals(false, PackageSnapshotBuilder.toMap(pkg().copy(photoUri = ""))["has_photo"])
        assertEquals(
            true,
            PackageSnapshotBuilder.toMap(pkg().copy(photoUri = null, itemPhotoUris = listOf("file:///photos/a.jpg")))["has_photo"]
        )
    }
}
