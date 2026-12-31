package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantCommandValidatorTest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun pkg(
        id: Long,
        tracking: String = "",
        local: String? = null,
        externalOrderId: String? = null,
        isReceived: Boolean = false,
        courier: String? = null,
        eta: Long? = null
    ) = TrackedPackage(
        id = id,
        trackingNumber = tracking,
        name = "Package $id",
        photoUri = null,
        status = PackageStatus.IN_TRANSIT,
        statusDescription = "",
        lastEvent = null,
        events = emptyList(),
        lastUpdated = 0L,
        isReceived = isReceived,
        createdAt = 0L,
        estimatedDeliveryTime = eta,
        daysInTransit = null,
        originCountry = null,
        destCountry = null,
        externalOrderId = externalOrderId,
        destCarrier = courier?.let { com.michlind.packagetracker.domain.model.DestCarrierInfo(it, null, null, null) },
        localTrackingNumber = local
    )

    private val packages = listOf(
        pkg(1, tracking = "LP00000001", externalOrderId = "ali:8200000001"),
        pkg(2, tracking = "MANUAL-0002", local = "IL-22222222"),
        pkg(3, tracking = "RECEIVED-003", isReceived = true),
        pkg(4, tracking = "ASSIST-0004", externalOrderId = "assistant:shop:old-4"),
        pkg(5, tracking = "LP00000005", externalOrderId = "ali-edited:8200000005"),
        pkg(6, courier = "Example Post", eta = now + day)
    )

    private fun context(
        abilities: Set<AssistantAbility> = AssistantAbility.entries.toSet(),
        connected: Boolean = true,
        seen: Map<String, Long> = emptyMap()
    ) = AssistantContext(connected, abilities, now, packages, seen)

    private fun add(
        text: Map<String, String> = emptyMap(),
        times: Map<String, Long> = emptyMap(),
        without: Set<String> = emptySet(),
        numbers: Map<String, Double> = emptyMap()
    ) = CloudCommand(
        id = "c1", type = "add_package", packageId = null, value = null,
        text = (mapOf("name" to "Wireless headphones", "source_key" to "shop:112-1") + text) - without,
        times = times, numbers = numbers
    )

    private fun update(
        packageId: String? = "2",
        text: Map<String, String> = mapOf("package_status" to "OUT_FOR_DELIVERY"),
        times: Map<String, Long> = emptyMap(),
        numbers: Map<String, Double> = emptyMap()
    ) = CloudCommand(
        id = "c2", type = "update_tracking", packageId = packageId, value = null,
        text = text, times = times, numbers = numbers
    )

    private fun validate(command: CloudCommand, context: AssistantContext = context()) =
        AssistantCommandValidator.validate(command, context)

    private fun assertRejected(reason: String, decision: AssistantDecision, existing: Long? = null) {
        assertEquals(AssistantDecision.Reject(reason, existing), decision)
    }

    // --- who may send what -------------------------------------------------

    @Test
    fun `each type needs its own switch`() {
        val onlyLocal = context(abilities = setOf(AssistantAbility.SET_LOCAL_TRACKING))
        assertRejected("sender_not_allowed", validate(add(), onlyLocal))
        assertRejected("sender_not_allowed", validate(update(), onlyLocal))

        val onlyAdd = context(abilities = setOf(AssistantAbility.ADD_PACKAGE))
        assertTrue(validate(add(), onlyAdd) is AssistantDecision.Add)
        assertRejected("sender_not_allowed", validate(update(), onlyAdd))

        val onlyUpdate = context(abilities = setOf(AssistantAbility.UPDATE_TRACKING))
        assertRejected("sender_not_allowed", validate(add(), onlyUpdate))
        assertTrue(validate(update(), onlyUpdate) is AssistantDecision.Update)
    }

    @Test
    fun `nothing is accepted while no assistant is connected`() {
        assertRejected("sender_not_allowed", validate(add(), context(connected = false)))
        assertRejected("sender_not_allowed", validate(update(), context(connected = false)))
    }

    @Test
    fun `other types are not handled here`() {
        assertRejected("unknown_type", validate(add().copy(type = "delete_package")))
        assertRejected("unknown_type", validate(add().copy(type = "set_local_tracking")))
        assertRejected("unknown_type", validate(add().copy(type = null)))
    }

    // --- add_package: fields -------------------------------------------------

    @Test
    fun `a full add request is accepted with cleaned values`() {
        val decision = validate(
            add(
                text = mapOf(
                    "name" to "  Wireless\n headphones\u200B ",
                    "source_key" to "Shop:112-1",
                    "tracking" to "LX123456789DE",
                    "local_tracking" to "IL-99999999",
                    "order_id" to "112-1",
                    "store" to "Example Shop",
                    "courier" to "Example Post",
                    "package_status" to "SHIPPED",
                    "event_text" to "Handed to\tthe courier"
                ),
                times = mapOf("event_at" to now - day, "eta" to now + 7 * day)
            )
        ) as AssistantDecision.Add
        assertEquals(
            AddPackageRequest(
                name = "Wireless headphones",
                sourceKey = "shop:112-1",
                tracking = "LX123456789DE",
                localTracking = "IL-99999999",
                orderId = "112-1",
                store = "Example Shop",
                courier = "Example Post",
                status = PackageStatus.SHIPPED,
                eventText = "Handed to the courier",
                eventAtMs = now - day,
                etaMs = now + 7 * day
            ),
            decision.request
        )
    }

    @Test
    fun `name and source key are required and limited`() {
        assertRejected("invalid_name", validate(add(without = setOf("name"))))
        assertRejected("invalid_name", validate(add(mapOf("name" to "   "))))
        assertRejected("invalid_name", validate(add(mapOf("name" to "\u0000\u0007"))))
        assertRejected("invalid_name", validate(add(mapOf("name" to "x".repeat(121)))))
        assertTrue(validate(add(mapOf("name" to "x".repeat(120)))) is AssistantDecision.Add)

        assertRejected("invalid_source_key", validate(add(without = setOf("source_key"))))
        assertRejected("invalid_source_key", validate(add(mapOf("source_key" to "ab"))))
        assertRejected("invalid_source_key", validate(add(mapOf("source_key" to "k".repeat(121)))))
    }

    @Test
    fun `links are refused in every free text`() {
        for (link in listOf("see https://evil.example/x", "www.evil.example", "go to evil.example/pay now", "HTTP://X.Y")) {
            assertRejected("invalid_name", validate(add(mapOf("name" to link))))
            assertRejected(
                "invalid_event_text",
                validate(add(mapOf("event_text" to link), times = mapOf("event_at" to now)))
            )
            assertRejected("invalid_store", validate(add(mapOf("store" to link))))
            assertRejected("invalid_courier", validate(add(mapOf("courier" to link))))
        }
        // A dot alone is not a link.
        assertTrue(validate(add(mapOf("name" to "USB-C cable 1.5 m, v2.0"))) is AssistantDecision.Add)
        assertTrue(validate(add(mapOf("store" to "Example Shop Ltd."))) is AssistantDecision.Add)
    }

    @Test
    fun `control and invisible characters never reach the app`() {
        val decision = validate(add(mapOf("name" to "Head\u202Ephones\u0001 \r\n  new"))) as AssistantDecision.Add
        assertEquals("Headphones new", decision.request.name)
        assertEquals("a b c", AssistantText.clean(" a\u2028b\tc\u200F "))
    }

    @Test
    fun `tracking numbers have the same format as everywhere`() {
        for (bad in listOf("12345", "AB 123456", "x".repeat(41), "RR123456<b>", "")) {
            assertRejected("invalid_tracking", validate(add(mapOf("tracking" to bad))))
            assertRejected("invalid_local_tracking", validate(add(mapOf("local_tracking" to bad))))
        }
    }

    @Test
    fun `short texts are limited to 60 and the event text to 200`() {
        assertRejected("invalid_order_id", validate(add(mapOf("order_id" to "9".repeat(61)))))
        assertRejected("invalid_store", validate(add(mapOf("store" to "s".repeat(61)))))
        assertRejected("invalid_courier", validate(add(mapOf("courier" to " "))))
        assertRejected("invalid_event_text", validate(add(mapOf("event_text" to "e".repeat(201)))))
        assertTrue(validate(add(mapOf("event_text" to "e".repeat(200)))) is AssistantDecision.Add)
    }

    @Test
    fun `only the nine statuses are accepted`() {
        for (status in listOf("ORDER_PLACED", "SHIPPED", "IN_TRANSIT", "CUSTOMS", "ARRIVING", "OUT_FOR_DELIVERY",
            "AWAITING_PICKUP", "DELIVERED", "EXCEPTION")) {
            assertTrue(status, validate(add(mapOf("package_status" to status))) is AssistantDecision.Add)
        }
        for (status in listOf("UNKNOWN", "NOT_YET_SENT", "delivered", "RECEIVED", "")) {
            assertRejected("invalid_status", validate(add(mapOf("package_status" to status))))
        }
    }

    @Test
    fun `dates must be plausible`() {
        assertRejected("invalid_event_at", validate(add(times = mapOf("event_at" to now - 366 * day))))
        assertRejected("invalid_event_at", validate(add(times = mapOf("event_at" to now + 2 * day))))
        assertRejected("invalid_event_at", validate(add(times = mapOf("event_at" to 0L))))
        assertTrue(validate(add(times = mapOf("event_at" to now - 300 * day))) is AssistantDecision.Add)

        assertRejected("invalid_eta", validate(add(times = mapOf("eta" to now - 31 * day))))
        assertRejected("invalid_eta", validate(add(times = mapOf("eta" to now + 366 * day))))
        assertTrue(validate(add(times = mapOf("eta" to now + 200 * day))) is AssistantDecision.Add)
    }

    // --- add_package: duplicates ----------------------------------------------

    @Test
    fun `a source key used before is a duplicate, even after the package is gone`() {
        assertRejected("duplicate", validate(add(), context(seen = mapOf("shop:112-1" to 77L))), existing = 77L)
        // Upper and lower case are the same key.
        assertRejected(
            "duplicate",
            validate(add(mapOf("source_key" to "SHOP:112-1")), context(seen = mapOf("shop:112-1" to 77L))),
            existing = 77L
        )
        // A package that still carries the key, even if the key table lost it.
        assertRejected("duplicate", validate(add(mapOf("source_key" to "shop:old-4"))), existing = 4L)
    }

    @Test
    fun `a tracking number any package already has is a duplicate`() {
        assertRejected("duplicate", validate(add(mapOf("tracking" to "LP00000001"))), existing = 1L)
        assertRejected("duplicate", validate(add(mapOf("tracking" to "lp00000001"))), existing = 1L)
        // Across the two kinds of number, and for received packages too.
        assertRejected("duplicate", validate(add(mapOf("tracking" to "IL-22222222"))), existing = 2L)
        assertRejected("duplicate", validate(add(mapOf("local_tracking" to "MANUAL-0002"))), existing = 2L)
        assertRejected("duplicate", validate(add(mapOf("tracking" to "RECEIVED-003"))), existing = 3L)
    }

    @Test
    fun `an AliExpress order id is a duplicate`() {
        assertRejected("duplicate", validate(add(mapOf("order_id" to "8200000001"))), existing = 1L)
        assertRejected("duplicate", validate(add(mapOf("order_id" to "8200000005"))), existing = 5L)
        assertTrue(validate(add(mapOf("order_id" to "8200000009"))) is AssistantDecision.Add)
    }

    @Test
    fun `a package with no tracking number does not match everything`() {
        // Package 6 has an empty tracking number; a new one without numbers is still new.
        assertTrue(validate(add()) is AssistantDecision.Add)
    }

    // --- update_tracking --------------------------------------------------------

    @Test
    fun `an update names an existing package that is not received`() {
        assertRejected("invalid_package_id", validate(update(packageId = null)))
        assertRejected("invalid_package_id", validate(update(packageId = "2; DROP")))
        assertRejected("invalid_package_id", validate(update(packageId = "-2")))
        assertRejected("unknown_package", validate(update(packageId = "999")))
        assertRejected("package_received", validate(update(packageId = "3")))
    }

    @Test
    fun `an update must change something`() {
        assertRejected("nothing_to_change", validate(update(text = emptyMap())))
        assertRejected("nothing_to_change", validate(update(text = mapOf("tracking" to "MANUAL-0002"))))
        assertRejected("nothing_to_change", validate(update(text = mapOf("local_tracking" to "il-22222222"))))
        assertRejected("nothing_to_change", validate(update(packageId = "6", text = mapOf("courier" to "Example Post"))))
        assertRejected(
            "nothing_to_change",
            validate(update(packageId = "6", text = emptyMap(), times = mapOf("eta" to now + day)))
        )
        // A time alone says nothing.
        assertRejected("nothing_to_change", validate(update(text = emptyMap(), times = mapOf("event_at" to now))))
    }

    @Test
    fun `a pickup point and a shelf number are fine in an event text`() {
        for (line in listOf(
            "Waiting at pickup point Super Yuda, shelf 12",
            "Ready at Locker 4 (Example Mall), shelf B-12/3",
            "ממתין בנקודת איסוף סופר יודה, מדף 12"
        )) {
            val add = validate(add(mapOf("event_text" to line), times = mapOf("event_at" to now - 1000)))
            assertTrue(line, add is AssistantDecision.Add)
            val update = validate(update(text = mapOf("event_text" to line), times = mapOf("event_at" to now - 1000)))
            assertEquals(line, (update as AssistantDecision.Update).request.eventText)
        }
    }

    @Test
    fun `an event text needs its time`() {
        assertRejected("invalid_event_at", validate(update(text = mapOf("event_text" to "Out for delivery"))))
        val ok = validate(
            update(text = mapOf("event_text" to "Out for delivery"), times = mapOf("event_at" to now - 1000))
        ) as AssistantDecision.Update
        assertEquals("Out for delivery", ok.request.eventText)
        assertEquals(now - 1000, ok.request.eventAtMs)
    }

    @Test
    fun `the main tracking number of an AliExpress package is locked`() {
        assertRejected("tracking_locked", validate(update(packageId = "1", text = mapOf("tracking" to "NEW-1234567"))))
        assertRejected("tracking_locked", validate(update(packageId = "5", text = mapOf("tracking" to "NEW-1234567"))))
        // Everything else about it may be reported.
        val other = validate(
            update(packageId = "1", text = mapOf("local_tracking" to "IL-11111111", "package_status" to "CUSTOMS"))
        ) as AssistantDecision.Update
        assertEquals("IL-11111111", other.request.localTracking)
        assertNull(other.request.tracking)
        // Repeating the number it already has is not a change, so not a lock violation.
        assertTrue(
            validate(update(packageId = "1", text = mapOf("tracking" to "LP00000001", "package_status" to "CUSTOMS")))
                is AssistantDecision.Update
        )
    }

    @Test
    fun `manual and assistant packages may get a new tracking number`() {
        val manual = validate(update(packageId = "2", text = mapOf("tracking" to "NEW-1234567"))) as AssistantDecision.Update
        assertEquals("NEW-1234567", manual.request.tracking)
        assertTrue(validate(update(packageId = "4", text = mapOf("tracking" to "NEW-1234567"))) is AssistantDecision.Update)
        assertTrue(validate(update(packageId = "6", text = mapOf("tracking" to "NEW-1234567"))) is AssistantDecision.Update)
    }

    @Test
    fun `a number another package has cannot be given to this one`() {
        assertRejected("duplicate", validate(update(packageId = "2", text = mapOf("tracking" to "LP00000001"))), existing = 1L)
        assertRejected("duplicate", validate(update(packageId = "4", text = mapOf("local_tracking" to "IL-22222222"))), existing = 2L)
    }

    @Test
    fun `update fields are checked like add fields`() {
        assertRejected("invalid_status", validate(update(text = mapOf("package_status" to "UNKNOWN"))))
        assertRejected("invalid_tracking", validate(update(text = mapOf("tracking" to "bad one"))))
        assertRejected("invalid_courier", validate(update(text = mapOf("courier" to "c".repeat(61)))))
        assertRejected(
            "invalid_event_text",
            validate(update(text = mapOf("event_text" to "pay at https://x.example/a"), times = mapOf("event_at" to now)))
        )
        assertRejected("invalid_eta", validate(update(text = emptyMap(), times = mapOf("eta" to now + 400 * day))))
    }

    // --- the stored form of a waiting request --------------------------------------

    @Test
    fun `a request survives being stored while it waits for approval`() {
        val request = AddPackageRequest(
            name = "Wireless headphones", sourceKey = "shop:112-1", tracking = "LX123456789DE",
            localTracking = "IL-99999999", orderId = "112-1", store = "Example Shop", courier = "Example Post",
            status = PackageStatus.SHIPPED, eventText = "Handed over", eventAtMs = now - day, etaMs = now + day,
            price = AssistantPrice(129.9, "ILS")
        )
        assertEquals(request, AddPackageRequest.fromFields(request.toFields()))
        val minimal = AddPackageRequest(name = "Cable", sourceKey = "shop:1")
        assertEquals(minimal, AddPackageRequest.fromFields(minimal.toFields()))
        assertNull(AddPackageRequest.fromFields(mapOf("name" to "Cable")))
    }

    @Test
    fun `approval checks for duplicates again`() {
        val request = AddPackageRequest(name = "Cable", sourceKey = "shop:1", tracking = "LP00000001")
        assertEquals(
            AssistantDecision.Reject("duplicate", 1L),
            AssistantCommandValidator.checkAdd(request, context())
        )
        assertEquals(
            AssistantDecision.Add(request.copy(tracking = null)),
            AssistantCommandValidator.checkAdd(request.copy(tracking = null), context())
        )
    }

    // --- the daily limit ------------------------------------------------------------

    @Test
    fun `forty a day, a hundred on the first day of adding`() {
        assertEquals(40, AssistantRateLimit.remaining(now, addEnabledAtMs = 0L, handledInWindow = 0))
        assertEquals(1, AssistantRateLimit.remaining(now, addEnabledAtMs = 0L, handledInWindow = 39))
        assertEquals(0, AssistantRateLimit.remaining(now, addEnabledAtMs = 0L, handledInWindow = 40))
        assertEquals(0, AssistantRateLimit.remaining(now, addEnabledAtMs = 0L, handledInWindow = 500))

        assertEquals(100, AssistantRateLimit.remaining(now, addEnabledAtMs = now - 1000, handledInWindow = 0))
        assertEquals(60, AssistantRateLimit.remaining(now, addEnabledAtMs = now - 23 * 3600_000L, handledInWindow = 40))
        // After 24 hours it is the daily limit again.
        assertEquals(0, AssistantRateLimit.remaining(now, addEnabledAtMs = now - day, handledInWindow = 40))
        assertEquals(40, AssistantRateLimit.remaining(now, addEnabledAtMs = now - 3 * day, handledInWindow = 0))
        // A clock that went backwards gives no bonus.
        assertEquals(40, AssistantRateLimit.remaining(now, addEnabledAtMs = now + day, handledInWindow = 0))
    }

    @Test
    fun `ask before adding is off unless the owner turns it on`() {
        assertFalse(AssistantDefaults.ASK_BEFORE_ADDING)
    }

    @Test
    fun `each ability has its own switch and command type`() {
        assertEquals(
            listOf("set_local_tracking" to "can_set_local_tracking", "add_package" to "can_add_package", "update_tracking" to "can_update_tracking"),
            AssistantAbility.entries.map { it.commandType to it.linkField }
        )
        assertEquals(AssistantAbility.ADD_PACKAGE, AssistantAbility.ofCommandType("add_package"))
        assertNull(AssistantAbility.ofCommandType("delete_package"))
    }

    // --- pictures ---------------------------------------------------------------

    @Test
    fun `a picture address travels with an add and with an update`() {
        val added = validate(add(text = mapOf("image_url" to " https://cdn.shop.com/p/1.jpg "))) as AssistantDecision.Add
        assertEquals("https://cdn.shop.com/p/1.jpg", added.request.imageUrl)
        assertEquals(added.request, AddPackageRequest.fromFields(added.request.toFields()))

        val updated = validate(update(text = mapOf("package_status" to "OUT_FOR_DELIVERY", "image_url" to "https://cdn.shop.com/p/1.jpg")))
        assertEquals("https://cdn.shop.com/p/1.jpg", (updated as AssistantDecision.Update).request.imageUrl)
    }

    @Test
    fun `a picture alone is a change`() {
        val decision = validate(update(text = mapOf("image_url" to "https://cdn.shop.com/p/1.jpg")))
        assertTrue(decision is AssistantDecision.Update)
    }

    // --- price --------------------------------------------------------------

    private fun price(amount: Double) = mapOf("price" to amount)
    private val ils = mapOf("currency" to "ILS")

    @Test
    fun `a price travels with an add and with an update`() {
        val added = validate(add(text = ils, numbers = price(129.904))) as AssistantDecision.Add
        assertEquals(AssistantPrice(129.9, "ILS"), added.request.price)
        // By itself it is a change.
        val updated = validate(update(text = ils, numbers = price(50.0))) as AssistantDecision.Update
        assertEquals(AssistantPrice(50.0, "ILS"), updated.request.price)
        assertNull(updated.request.status)
    }

    @Test
    fun `a price needs a sensible amount and a real currency`() {
        for (bad in listOf(0.0, 0.001, -1.0, 10_000_001.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertRejected("invalid_price", validate(add(text = ils, numbers = price(bad))))
        }
        assertRejected("invalid_price", validate(add(text = ils)))
        // Sent as text.
        assertRejected("invalid_price", validate(add(text = ils + ("price" to "129.90"))))
        assertRejected("invalid_price", validate(add(text = mapOf("price" to "129.90"))))
        for (bad in listOf("ils", "NIS", "₪", "")) {
            assertRejected("invalid_currency", validate(add(text = mapOf("currency" to bad), numbers = price(5.0))))
        }
        assertRejected("invalid_currency", validate(update(text = emptyMap(), numbers = price(5.0))))
    }

    @Test
    fun `only a missing price or the assistant's own is changed`() {
        val priced = packages.map { it.copy(priceAmount = 20.0, priceCurrency = "₪") }
        val context = context().copy(packages = priced)
        fun send(id: String, amount: Double) = validate(update(id, text = ils, numbers = price(amount)), context)
        assertRejected("price_locked", send("1", 30.0))
        assertRejected("price_locked", send("2", 30.0))
        assertTrue(send("4", 30.0) is AssistantDecision.Update)
        assertRejected("nothing_to_change", send("2", 20.0))
        // AliExpress without a price takes one.
        assertTrue(validate(update("1", text = ils, numbers = price(30.0))) is AssistantDecision.Update)
    }

    @Test
    fun `a received package takes a price and nothing else`() {
        assertTrue(validate(update("3", text = ils, numbers = price(30.0))) is AssistantDecision.Update)
        assertRejected("package_received", validate(update("3", text = ils + ("package_status" to "DELIVERED"), numbers = price(30.0))))
        assertRejected("package_received", validate(update("3", text = ils + ("image_url" to "https://a.example/b.jpg"), numbers = price(30.0))))
    }

    @Test
    fun `a bad picture address never rejects the request`() {
        // It is judged when the picture is fetched; the package comes first.
        for (url in listOf("http://10.0.0.1/a.jpg", "not a link", "https://localhost/x")) {
            assertTrue(url, validate(add(text = mapOf("image_url" to url))) is AssistantDecision.Add)
        }
        assertNull((validate(add(text = mapOf("image_url" to "   "))) as AssistantDecision.Add).request.imageUrl)
    }
}
