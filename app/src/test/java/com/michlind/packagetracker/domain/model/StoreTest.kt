package com.michlind.packagetracker.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreTest {

    private fun pkg(externalOrderId: String?, storeName: String? = null) = TrackedPackage(
        id = 1, trackingNumber = "", name = "x", photoUri = null, status = PackageStatus.IN_TRANSIT,
        statusDescription = "", lastEvent = null, events = emptyList(), lastUpdated = 0, isReceived = false,
        createdAt = 0, estimatedDeliveryTime = null, daysInTransit = null, originCountry = null,
        destCountry = null, externalOrderId = externalOrderId, storeName = storeName
    )

    @Test
    fun `every shop is found by the name the assistant is told to send`() {
        for (store in Store.entries) {
            assertEquals(store, Store.fromName(store.displayName))
            assertEquals(store, Store.fromName(" ${store.displayName.uppercase()} "))
        }
    }

    @Test
    fun `no two shops share a name`() {
        assertEquals(Store.entries.size, Store.entries.map { it.displayName.lowercase() }.distinct().size)
        assertTrue(Store.entries.all { it.displayName.length <= 60 })
    }

    @Test
    fun `other spellings are recognised`() {
        assertEquals(Store.AMAZON, Store.fromName("Amazon.com"))
        assertEquals(Store.AMAZON, Store.fromName("amazon.co.uk"))
        assertEquals(Store.AMAZON, Store.fromName("Amazon Marketplace"))
        assertEquals(Store.KSP, Store.fromName("KSP.co.il"))
        assertEquals(Store.KSP, Store.fromName("K.S.P"))
        assertEquals(Store.SUPER_PHARM, Store.fromName("Super-Pharm Online"))
        assertEquals(Store.SUPER_PHARM, Store.fromName("superpharm"))
        assertEquals(Store.SUPER_PHARM, Store.fromName("סופר-פארם"))
        assertEquals(Store.TERMINAL_X, Store.fromName("TerminalX"))
        assertEquals(Store.MACHSANEI_HASHMAL, Store.fromName("מחסני חשמל"))
        assertEquals(Store.NEXT, Store.fromName("Next Israel"))
        assertEquals(Store.BEZEQ, Store.fromName("Bezeq Store"))
        assertEquals(Store.BEZEQ, Store.fromName("bezeqstore.co.il"))
        assertEquals(Store.FOX, Store.fromName("FOX HOME"))
        assertEquals(Store.IVORY, Store.fromName("ivory.co.il"))
    }

    @Test
    fun `a shop that only looks similar is not taken for one`() {
        for (name in listOf(null, "", "  ", "www", "Next Level Toys", "Ace of Base Records", "Amazonia Plants", "Keter", "Bug Hunters", "Fox Racing", "Asus", "אסוס", "The Amazon Shop Bag")) {
            assertNull(name, Store.fromName(name))
        }
    }

    @Test
    fun `an AliExpress order is AliExpress whatever its seller is called`() {
        assertEquals(Store.ALIEXPRESS, pkg("ali:123", "Amazon Tools Store").store)
        assertEquals(Store.ALIEXPRESS, pkg("ali-edited:123").store)
    }

    @Test
    fun `an assistant package uses its shop, then its key, then the robot`() {
        assertEquals(PackageMark.Shop(Store.KSP), pkg("assistant:x:1", "KSP").mark)
        assertEquals(PackageMark.Shop(Store.AMAZON), pkg("assistant:amazon:112-3").mark)
        assertEquals(PackageMark.Assistant, pkg("assistant:exampleshop:1", "Example Shop").mark)
        assertEquals(PackageMark.Assistant, pkg("assistant:amazon").mark)
    }

    @Test
    fun `a hand-typed package has no mark`() {
        assertNull(pkg(null).mark)
    }

    @Test
    fun `packages under one image share a mark only when it is the same`() {
        val ali = pkg("ali:1")
        val ksp = pkg("assistant:ksp:1")
        assertEquals(PackageMark.Shop(Store.ALIEXPRESS), listOf(ali, ali.copy(id = 2)).commonMark())
        assertEquals(PackageMark.Assistant, listOf(ali, ksp).commonMark())
        assertNull(listOf(ali, pkg(null)).commonMark())
        assertNull(listOf(pkg(null)).commonMark())
    }
}
