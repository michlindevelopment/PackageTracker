package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.DestCarrierInfo
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

class PackageBackupTest {

    private fun event(at: Long, text: String = "event $at") = TrackingEvent(
        time = at, timeStr = "t$at", description = text, standardDescription = "std", actionCode = "CODE",
        groupDescription = "group", groupCurrentIconUrl = "https://example.com/a.png",
        groupHistoryIconUrl = "https://example.com/b.png", reportedStatus = "SHIPPED", reportedTimeKnown = true
    )

    private fun pkg(id: Long, order: String? = "ali:$id") = TrackedPackage(
        id = id, trackingNumber = "TN$id", name = "חבילה $id", photoUri = null, status = PackageStatus.IN_TRANSIT,
        statusDescription = "On the way", lastEvent = event(20), events = listOf(event(20), event(10)),
        lastUpdated = 500, isReceived = false, createdAt = 5, estimatedDeliveryTime = 900, daysInTransit = "3 days",
        originCountry = "CN", destCountry = "IL", externalOrderId = order, progressRate = 0.5f,
        destCarrier = DestCarrierInfo("Courier", "1", "https://example.com", "a@example.com"),
        localTrackingNumber = "LOCAL", itemCount = 2, receivedAt = 0, priceAmount = 12.5, priceCurrency = "₪",
        storeName = "Store", aliUrl = "https://example.com/item", assistantEvents = listOf(event(15)),
        orderNumber = "42", carrierStatus = PackageStatus.SHIPPED
    )

    private fun received(id: Long) = pkg(id).copy(isReceived = true, receivedAt = 700, status = PackageStatus.DELIVERED)

    @Test
    fun `everything but the row id, the photos and the raw answer comes back`() {
        val full = pkg(7).copy(
            photoUri = "file:///photo.jpg", itemPhotoUris = listOf("file:///1.jpg"),
            rawApiJson = "{}", assistantPhotoUri = "file:///photo.jpg"
        )
        assertEquals(listOf(pkg(7).copy(id = 0)), PackageBackup.decode(PackageBackup.encode(listOf(full))))
    }

    @Test
    fun `a package with nothing filled in comes back too`() {
        val bare = TrackedPackage(
            trackingNumber = "", name = "x", photoUri = null, status = PackageStatus.NOT_YET_SENT, statusDescription = "",
            lastEvent = null, events = emptyList(), lastUpdated = 0, isReceived = false, createdAt = 0,
            estimatedDeliveryTime = null, daysInTransit = null, originCountry = null, destCountry = null
        )
        assertEquals(listOf(bare), PackageBackup.decode(PackageBackup.encode(listOf(bare))))
    }

    @Test
    fun `packages come back in the order they were added`() {
        val back = PackageBackup.decode(PackageBackup.encode(listOf(pkg(3), pkg(1), pkg(2))))
        assertEquals(listOf("TN1", "TN2", "TN3"), back.map { it.trackingNumber })
    }

    @Test
    fun `too large, received packages keep only the first and last event`() {
        val random = Random(1)
        val noise = (1L..60L).map { at -> event(at, random.nextBytes(60).joinToString("")) }
        val packages = listOf(pkg(1).copy(events = noise), received(2).copy(events = noise))
        val whole = PackageBackup.encode(packages)
        val back = PackageBackup.decode(PackageBackup.encode(packages, maxBytes = whole.size - 1))
        assertEquals(noise, back[0].events)
        assertEquals(listOf(noise.first(), noise.last()), back[1].events)
        assertThrows(java.io.IOException::class.java) { PackageBackup.encode(packages, maxBytes = 10) }
    }

    @Test
    fun `a backup this version cannot read is an error, never an empty list`() {
        fun zip(text: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()
        for (bad in listOf(byteArrayOf(1, 2, 3), zip("nonsense"), zip("{}"), zip("""{"v":2,"packages":[]}"""))) {
            assertThrows(PackageBackup.UnreadableException::class.java) { PackageBackup.decode(bad) }
        }
    }

    @Test
    fun `a lookup that found nothing new is not worth saving, anything else is`() {
        val before = PackageBackup.fingerprint(listOf(pkg(1)))
        assertEquals(before, PackageBackup.fingerprint(listOf(pkg(1).copy(lastUpdated = 999))))
        assertNotEquals(before, PackageBackup.fingerprint(listOf(pkg(1).copy(isReceived = true))))
        assertNotEquals(before, PackageBackup.fingerprint(listOf(pkg(1), pkg(2))))
    }

    @Test
    fun `an empty phone gets everything`() {
        val saved = listOf(pkg(1), received(2), pkg(3, order = null))
        assertEquals(PackageBackup.Merge(saved, emptyList()), PackageBackup.merge(emptyList(), saved))
    }

    @Test
    fun `restoring twice adds nothing the second time`() {
        val saved = listOf(pkg(1), received(2), pkg(3, order = null), pkg(4, order = null))
        assertEquals(PackageBackup.Merge(emptyList(), emptyList()), PackageBackup.merge(saved, saved))
    }

    @Test
    fun `orders the sync already brought back are filled in, not doubled`() {
        val fromSync = received(9).copy(
            externalOrderId = "ali:2", trackingNumber = "TN2", name = "New name", createdAt = 0, receivedAt = 0,
            priceAmount = null, priceCurrency = null, events = emptyList(), lastEvent = null, assistantEvents = emptyList(),
            photoUri = "file:///new.jpg"
        )
        val merge = PackageBackup.merge(listOf(fromSync), listOf(received(2)))
        assertTrue(merge.add.isEmpty())
        val filled = merge.update.single()
        assertEquals(9L, filled.id)
        assertEquals("New name", filled.name)
        assertEquals("file:///new.jpg", filled.photoUri)
        assertEquals(5L, filled.createdAt)
        assertEquals(700L, filled.receivedAt)
        assertEquals(12.5, filled.priceAmount!!, 0.0)
        assertEquals("₪", filled.priceCurrency)
        assertEquals(received(2).events, filled.events)
    }

    @Test
    fun `what the phone has wins over the backup`() {
        val here = received(1).copy(receivedAt = 800, createdAt = 6, priceAmount = 1.0, priceCurrency = "$", storeName = "Mine")
        assertEquals(PackageBackup.Merge(emptyList(), emptyList()), PackageBackup.merge(listOf(here), listOf(pkg(1))))
    }

    @Test
    fun `received in the backup stays received`() {
        val merge = PackageBackup.merge(listOf(pkg(1)), listOf(received(1)))
        assertTrue(merge.update.single().isReceived)
        assertEquals(700L, merge.update.single().receivedAt)
    }

    @Test
    fun `an edited order is still the same order`() {
        val merge = PackageBackup.merge(listOf(pkg(1)), listOf(pkg(1, order = "ali-edited:1")))
        assertTrue(merge.add.isEmpty())
    }

    @Test
    fun `two orders in one parcel stay two packages`() {
        val a = pkg(1).copy(trackingNumber = "SAME", name = "Same")
        val b = pkg(2).copy(trackingNumber = "SAME", name = "Same")
        assertEquals(listOf(b), PackageBackup.merge(listOf(a), listOf(a, b)).add)
    }

    @Test
    fun `two equal packages added by hand stay two`() {
        val a = pkg(1, order = null).copy(trackingNumber = "SAME", name = "Same")
        assertEquals(1, PackageBackup.merge(listOf(a), listOf(a, a.copy(id = 2))).add.size)
    }
}
