package com.michlind.packagetracker.ui.statistics

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import com.michlind.packagetracker.domain.model.isMock
import com.michlind.packagetracker.domain.repository.PackageRepository
import com.michlind.packagetracker.ui.preview.sampleEvent
import com.michlind.packagetracker.ui.preview.samplePackage
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.Calendar

/** Months, stores and delivery times on the Statistics page. */
class SpendingStatsTest {

    private val viewModel = StatisticsViewModel(
        Proxy.newProxyInstance(
            PackageRepository::class.java.classLoader, arrayOf(PackageRepository::class.java)
        ) { _, _, _ -> flowOf(emptyList<TrackedPackage>()) } as PackageRepository
    )

    private val thisMonth = System.currentTimeMillis()
    private val lastMonth = Calendar.getInstance().apply { add(Calendar.MONTH, -1) }.timeInMillis

    private fun order(price: Double, orderedAt: Long, vararg eventTimes: Long): TrackedPackage {
        val events: List<TrackingEvent> = eventTimes.map { sampleEvent().copy(time = it) }
        return samplePackage().copy(
            priceAmount = price, priceCurrency = "₪", createdAt = orderedAt,
            events = events, lastEvent = events.maxByOrNull { it.time }
        )
    }

    private fun stats(vararg orders: TrackedPackage) =
        viewModel.buildStats(inProgress = orders.toList(), received = emptyList())

    @Test
    fun `an order counts in the month it was placed`() {
        val s = stats(order(10.0, thisMonth), order(5.0, lastMonth, thisMonth))
        assertEquals(10.0, s.spentThisMonth, 0.001)
        assertEquals(5.0, s.spentLastMonth, 0.001)
        assertEquals(1, s.ordersThisMonth)
    }

    @Test
    fun `without an order date the first tracking event decides the month`() {
        val s = stats(order(10.0, 0, thisMonth), order(5.0, 0, thisMonth, lastMonth))
        assertEquals(10.0, s.spentThisMonth, 0.001)
        assertEquals(5.0, s.spentLastMonth, 0.001)
        assertEquals(listOf(5.0, 10.0), s.spentPerMonth.takeLast(2).map { it.amount })
        assertEquals(1, s.ordersThisMonth)
    }

    @Test
    fun `with no date at all it is only in the total`() {
        val s = stats(order(10.0, 0))
        assertEquals(0.0, s.spentThisMonth, 0.001)
        assertEquals(10.0, s.spentTotal, 0.001)
    }

    // --- stores -------------------------------------------------------------

    private fun ali(price: Double?, seller: String, orderedAt: Long = thisMonth) = order(price ?: 0.0, orderedAt)
        .copy(externalOrderId = "ali:$seller$price", storeName = seller, priceAmount = price)

    private fun shop(price: Double?, store: String?, addedAt: Long = thisMonth) = order(price ?: 0.0, addedAt)
        .copy(externalOrderId = "assistant:x:$store$price", storeName = store, priceAmount = price)

    @Test
    fun `spending is split into AliExpress and all other stores`() {
        val s = stats(
            ali(10.0, "drillforce Store"), ali(20.0, "Cable Shop", lastMonth),
            shop(100.0, "Amazon"), shop(50.0, "Corner shop", lastMonth), shop(null, "KSP")
        )
        assertEquals(30.0, s.aliSpentTotal, 0.001)
        assertEquals(10.0, s.aliSpentThisMonth, 0.001)
        assertEquals(150.0, s.otherSpentTotal, 0.001)
        assertEquals(100.0, s.otherSpentThisMonth, 0.001)
        assertEquals(s.spentTotal, s.aliSpentTotal + s.otherSpentTotal, 0.001)
        assertEquals(s.spentThisMonth, s.aliSpentThisMonth + s.otherSpentThisMonth, 0.001)
        assertEquals(1, s.otherUnpricedOrders)
    }

    @Test
    fun `top stores are shops, not the sellers inside AliExpress`() {
        val s = stats(
            ali(10.0, "drillforce Store"), ali(20.0, "Cable Shop"),
            shop(100.0, "amazon.com"), shop(5.0, "Corner shop"), shop(6.0, "corner Shop "), shop(1.0, null)
        )
        assertEquals(listOf("Amazon", "AliExpress", "Corner shop"), s.topStores.map { it.name })
        assertEquals(listOf(1, 2, 2), s.topStores.map { it.orders })
        assertEquals(3, s.storeCount)
        assertNull(s.topStores.last().store)
    }

    @Test
    fun `a month lists its orders with store and price`() {
        val dollars = shop(7.0, "eBay").copy(priceCurrency = "USD")
        val months = stats(ali(10.0, "drillforce Store"), shop(null, "KSP"), dollars, shop(5.0, "Amazon", lastMonth), ali(1.0, "X"))
            .spentPerMonth.takeLast(2)
        assertEquals(listOf("Amazon"), months[0].orders.map { it.storeName })
        assertEquals(setOf("AliExpress", "KSP", "eBay"), months[1].orders.map { it.storeName }.toSet())
        assertEquals(4, months[1].orders.size)
        // Another currency is listed with its own price, and not added up.
        assertEquals(11.0, months[1].amount, 0.001)
        assertNull(months[1].orders.single { it.storeName == "KSP" }.price)
    }

    @Test
    fun `mock packages fill the statistics`() {
        val mocks = com.michlind.packagetracker.domain.model.MockPackages.fromOtherStores()
        val (received, open) = mocks.partition { it.isReceived }
        val s = viewModel.buildStats(inProgress = open, received = received)
        assertEquals(6, s.storeCount)
        assertEquals(8.5, s.averageDeliveryDays!!, 0.001)
        assertEquals(1, s.otherUnpricedOrders)
        assertTrue(mocks.all { it.isMock })
        assertFalse(samplePackage().isMock)
    }

    // --- delivery time --------------------------------------------------------

    private val day = 24L * 60 * 60 * 1000

    private fun delivered(orderedAt: Long, days: Int, id: String = "ali:1") =
        order(1.0, orderedAt, thisMonth).copy(
            externalOrderId = id, createdAt = if (orderedAt > 0) thisMonth - days * day else 0, isReceived = true
        )

    private fun deliveryStats(vararg received: TrackedPackage) =
        viewModel.buildStats(inProgress = emptyList(), received = received.toList())

    @Test
    fun `the average uses real order dates only`() {
        val s = deliveryStats(
            delivered(1, 10), delivered(1, 20), delivered(1, 30),
            // No order date, and one that only says when it was added to the app.
            delivered(0, 0), delivered(1, 1, id = "assistant:shop:1"), delivered(1, 1, id = "")
        )
        assertEquals(20.0, s.averageDeliveryDays!!, 0.001)
        assertEquals(3, s.deliverySample)
    }

    @Test
    fun `too few order dates give no number at all`() {
        val s = deliveryStats(delivered(1, 1), delivered(1, 2), delivered(1, 1, id = "assistant:shop:1"))
        assertNull(s.averageDeliveryDays)
        assertNull(s.medianDeliveryDays)
        assertNull(s.fastestDeliveryDays)
    }

    @Test
    fun `an order the assistant reported with its time counts`() {
        fun reported(days: Int) = delivered(1, 0, id = "assistant:shop:$days").copy(
            assistantEvents = listOf(
                sampleEvent().copy(
                    time = thisMonth - days * day, reportedStatus = PackageStatus.ORDER_PLACED.name, reportedTimeKnown = true
                )
            )
        )
        assertEquals(6.0, deliveryStats(reported(4), reported(6), reported(8)).averageDeliveryDays!!, 0.001)
    }
}
