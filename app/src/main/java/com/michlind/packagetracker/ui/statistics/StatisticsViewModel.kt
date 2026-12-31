package com.michlind.packagetracker.ui.statistics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michlind.packagetracker.domain.cloudsync.AssistantPackages
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.Store
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.store
import com.michlind.packagetracker.domain.repository.PackageRepository
import com.michlind.packagetracker.util.Money
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt

/** One bar of the "Delivered per month" chart. */
data class MonthStat(
    val label: String,
    val count: Int
)

/** One bar of the "Spent per month" chart. */
data class SpendMonth(
    val label: String,
    val amount: Double,
    // Every order of the month, newest first, also without a price.
    val orders: List<MonthOrder>
)

data class MonthOrder(
    val name: String,
    val storeName: String?,
    val store: Store?,
    // In its own currency; null when not known.
    val price: Double?,
    val currency: String?
)

/** A shop: all AliExpress sellers together are one, AliExpress. */
data class StoreStat(
    val name: String,
    // Set when the app has an icon for it.
    val store: Store?,
    val orders: Int,
    // Spent with this store in the main currency; 0 when no order has a price.
    val spent: Double
)

data class BigOrder(
    val name: String,
    val amount: Double
)

data class StatsUiState(
    // True only until the first flow emission arrives, so the screen can
    // avoid flashing the "no packages" empty state during the Room load.
    val isLoading: Boolean = true,
    val totalCount: Int = 0,
    val receivedCount: Int = 0,
    val inProgressCount: Int = 0,
    // Every product across all orders (a multi-item order counts each item).
    val totalItems: Int = 0,
    val storeCount: Int = 0,
    // Only statuses that actually occur, most common first.
    val statusCounts: List<Pair<PackageStatus, Int>> = emptyList(),
    // Last 6 calendar months, oldest first, current month last.
    val deliveredPerMonth: List<MonthStat> = emptyList(),

    // ── Delivery time: order date to delivery, over received packages whose
    // order date is really known. [deliverySample] says how many that is;
    // with fewer than MIN_DELIVERY_SAMPLE the numbers stay null.
    val averageDeliveryDays: Double? = null,
    val medianDeliveryDays: Double? = null,
    val fastestDeliveryDays: Double? = null,
    val slowestDeliveryDays: Double? = null,
    val deliverySample: Int = 0,

    // ── Spending. Totals cover the main currency only (the one most orders
    // use); [otherCurrencyOrders] counts the priced orders left out.
    val currencyToken: String? = null,
    val pricedOrders: Int = 0,
    val otherCurrencyOrders: Int = 0,
    val spentTotal: Double = 0.0,
    val spentThisMonth: Double = 0.0,
    val spentLastMonth: Double = 0.0,
    // The same money, split: AliExpress and every other shop.
    val aliSpentTotal: Double = 0.0,
    val aliSpentThisMonth: Double = 0.0,
    val otherSpentTotal: Double = 0.0,
    val otherSpentThisMonth: Double = 0.0,
    // Orders outside AliExpress that no price is known for.
    val otherUnpricedOrders: Int = 0,
    val ordersThisMonth: Int = 0,
    val averageOrderValue: Double = 0.0,
    // Last 12 calendar months, oldest first, current month last.
    val spentPerMonth: List<SpendMonth> = emptyList(),
    val topStores: List<StoreStat> = emptyList(),
    val biggestOrders: List<BigOrder> = emptyList()
)

@HiltViewModel
class StatisticsViewModel @Inject constructor(
    repository: PackageRepository
) : ViewModel() {

    // The three source flows are disjoint (active = not received & sent,
    // received, not-yet-sent), so together they cover every package exactly once.
    val uiState: StateFlow<StatsUiState> = combine(
        repository.getActivePackages(),
        repository.getReceivedPackages(),
        repository.getNotYetSentPackages()
    ) { active, received, notYetSent ->
        buildStats(inProgress = active + notYetSent, received = received)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = StatsUiState()
    )

    internal fun buildStats(
        inProgress: List<TrackedPackage>,
        received: List<TrackedPackage>
    ): StatsUiState {
        val all = inProgress + received

        val statusCounts = all
            .groupingBy { it.shownStatus }
            .eachCount()
            .toList()
            .sortedByDescending { it.second }

        val deliveryTimes = received.map { it.deliveryTimestamp() }.filter { it > 0 }

        // ── Delivery time ────────────────────────────────────────────────
        val deliveryDays = received
            .mapNotNull { pkg ->
                val ordered = pkg.orderDate() ?: return@mapNotNull null
                val days = (pkg.deliveryTimestamp() - ordered).toDouble() / DAY_MS
                // Plausibility window: nothing ships for over a year, so wilder
                // deltas are bad data, not slow packages.
                days.takeIf { it in 0.0..MAX_PLAUSIBLE_DELIVERY_DAYS }
            }
            .sorted()
        val shownDays = deliveryDays.takeIf { it.size >= MIN_DELIVERY_SAMPLE }.orEmpty()

        // ── Spending (main currency only) ─────────────────────────────────
        val priced = all.filter { (it.priceAmount ?: 0.0) > 0.0 }
        val byCurrency = priced.groupBy { Money.canonical(it.priceCurrency) }
        val main = byCurrency.values.maxByOrNull { it.size }.orEmpty()
        val currencyToken = main.firstOrNull { !it.priceCurrency.isNullOrBlank() }?.priceCurrency
        val spentTotal = main.sumOf { it.priceAmount ?: 0.0 }

        val now = Calendar.getInstance()
        val thisMonthKey = monthKey(now.timeInMillis)
        val lastMonthKey = thisMonthKey - 1
        val mainDated = main.filter { it.spendingDate() > 0 }
        val spentThisMonth = mainDated
            .filter { monthKey(it.spendingDate()) == thisMonthKey }
            .sumOf { it.priceAmount ?: 0.0 }
        val spentLastMonth = mainDated
            .filter { monthKey(it.spendingDate()) == lastMonthKey }
            .sumOf { it.priceAmount ?: 0.0 }
        val ordersThisMonth = all.count { it.spendingDate() > 0 && monthKey(it.spendingDate()) == thisMonthKey }

        val (aliSpending, otherSpending) = main.partition { it.store == Store.ALIEXPRESS }
        fun List<TrackedPackage>.spent() = sumOf { it.priceAmount ?: 0.0 }
        fun List<TrackedPackage>.inThisMonth() =
            filter { it.spendingDate() > 0 && monthKey(it.spendingDate()) == thisMonthKey }

        val stores = all
            .filter { it.shopName() != null }
            .groupBy { it.shopName()!!.lowercase(Locale.ROOT) }
        val topStores = stores.values
            .map { list ->
                StoreStat(
                    name = list.first().shopName()!!,
                    store = list.first().store,
                    orders = list.size,
                    spent = list
                        .filter { Money.canonical(it.priceCurrency) == Money.canonical(currencyToken) }
                        .sumOf { it.priceAmount ?: 0.0 }
                )
            }
            .sortedWith(compareByDescending<StoreStat> { it.spent }.thenByDescending { it.orders })
            .take(TOP_LIST_SIZE)

        val biggestOrders = main
            .sortedByDescending { it.priceAmount ?: 0.0 }
            .take(BIGGEST_ORDERS_SHOWN)
            .map { BigOrder(name = it.name.ifBlank { "Package" }, amount = it.priceAmount ?: 0.0) }

        return StatsUiState(
            isLoading = false,
            totalCount = all.size,
            receivedCount = received.size,
            inProgressCount = inProgress.size,
            totalItems = all.sumOf { it.itemCount.coerceAtLeast(1) },
            storeCount = stores.size,
            statusCounts = statusCounts,
            deliveredPerMonth = deliveredPerMonth(deliveryTimes),
            averageDeliveryDays = shownDays.takeIf { it.isNotEmpty() }?.average()?.round1(),
            medianDeliveryDays = median(shownDays)?.round1(),
            fastestDeliveryDays = shownDays.firstOrNull()?.round1(),
            slowestDeliveryDays = shownDays.lastOrNull()?.round1(),
            deliverySample = deliveryDays.size,
            currencyToken = currencyToken,
            pricedOrders = priced.size,
            otherCurrencyOrders = priced.size - main.size,
            spentTotal = spentTotal,
            spentThisMonth = spentThisMonth,
            spentLastMonth = spentLastMonth,
            aliSpentTotal = aliSpending.spent(),
            aliSpentThisMonth = aliSpending.inThisMonth().spent(),
            otherSpentTotal = otherSpending.spent(),
            otherSpentThisMonth = otherSpending.inThisMonth().spent(),
            otherUnpricedOrders = all.count { it.store != Store.ALIEXPRESS && (it.priceAmount ?: 0.0) <= 0.0 },
            ordersThisMonth = ordersThisMonth,
            averageOrderValue = if (main.isEmpty()) 0.0 else spentTotal / main.size,
            spentPerMonth = spentPerMonth(all.filter { it.spendingDate() > 0 }, currencyToken),
            topStores = topStores,
            biggestOrders = biggestOrders
        )
    }

    // Best guess for when a received package was actually delivered: its
    // newest tracking event, else the moment it was marked received, else the
    // last time we saw it change. Takes the newest event by time rather than
    // trusting list order.
    private fun TrackedPackage.deliveryTimestamp(): Long =
        events.maxOfOrNull { it.time }?.takeIf { it > 0 }
            ?: receivedAt.takeIf { it > 0 }
            ?: lastUpdated

    // When it was really ordered, or null. Only an AliExpress order's createdAt
    // is that (0 when it could not be read); for any other package it is when it
    // was added to the app, often days after it was sent. Those count only when
    // the assistant reported the order itself, with its time.
    private fun TrackedPackage.orderDate(): Long? =
        if (store == Store.ALIEXPRESS && !isFromAssistant) createdAt.takeIf { ordered ->
            // An order the import took over from the assistant may still carry
            // the time it was added, which is never before its first report.
            ordered > 0 && assistantEvents.none { it.time <= ordered }
        }
        else assistantEvents
            .filter { it.reportedTimeKnown && AssistantPackages.reportedStatus(it) == PackageStatus.ORDER_PLACED }
            .minOfOrNull { it.time }
            ?.takeIf { it > 0 }

    // When the money was spent: the order date, else the earliest thing known
    // about it (added to the app, or the first tracking event), else 0. Without
    // the fallback an order without a date is in the total but in no month.
    private fun TrackedPackage.spendingDate(): Long =
        orderDate()
            ?: (listOf(createdAt) + (events + assistantEvents).map { it.time })
                .filter { it > 0 }.minOrNull()
            ?: 0L

    // The shop, never the seller inside AliExpress; null when it is not known.
    private fun TrackedPackage.shopName(): String? =
        store?.displayName ?: storeName?.trim()?.takeIf { it.isNotEmpty() }

    private fun monthKey(time: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = time }
        return c.get(Calendar.YEAR) * 12 + c.get(Calendar.MONTH)
    }

    private fun median(sorted: List<Double>): Double? = when {
        sorted.isEmpty() -> null
        sorted.size % 2 == 1 -> sorted[sorted.size / 2]
        else -> (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
    }

    // Round to 1 decimal for display.
    private fun Double.round1(): Double = (this * 10).roundToInt() / 10.0

    // Buckets [deliveryTimes] into the last 6 calendar months (including the
    // current one), oldest first, labelled with the short month name.
    private fun deliveredPerMonth(deliveryTimes: List<Long>): List<MonthStat> {
        val monthFormat = SimpleDateFormat("MMM", Locale.getDefault())
        val calendar = Calendar.getInstance()
        return (DELIVERED_MONTHS_SHOWN - 1 downTo 0).map { monthsAgo ->
            val month = (calendar.clone() as Calendar).apply {
                add(Calendar.MONTH, -monthsAgo)
            }
            val key = month.get(Calendar.YEAR) * 12 + month.get(Calendar.MONTH)
            val count = deliveryTimes.count { time -> monthKey(time) == key }
            MonthStat(label = monthFormat.format(month.time), count = count)
        }
    }

    // Spend per calendar month of the order date, last 12 months, oldest first.
    private fun spentPerMonth(dated: List<TrackedPackage>, mainCurrency: String?): List<SpendMonth> {
        val monthFormat = SimpleDateFormat("MMM", Locale.getDefault())
        val calendar = Calendar.getInstance()
        return (SPEND_MONTHS_SHOWN - 1 downTo 0).map { monthsAgo ->
            val month = (calendar.clone() as Calendar).apply {
                add(Calendar.MONTH, -monthsAgo)
            }
            val key = month.get(Calendar.YEAR) * 12 + month.get(Calendar.MONTH)
            val inMonth = dated.filter { monthKey(it.spendingDate()) == key }
            SpendMonth(
                label = monthFormat.format(month.time),
                amount = inMonth
                    .filter { Money.canonical(it.priceCurrency) == Money.canonical(mainCurrency) }
                    .sumOf { it.priceAmount ?: 0.0 },
                orders = inMonth.sortedByDescending { it.spendingDate() }.map {
                    MonthOrder(
                        name = it.name.ifBlank { "Package" },
                        storeName = it.shopName(),
                        store = it.store,
                        price = it.priceAmount?.takeIf { price -> price > 0.0 },
                        currency = it.priceCurrency
                    )
                }
            )
        }
    }

    private companion object {
        const val DELIVERED_MONTHS_SHOWN = 6
        const val SPEND_MONTHS_SHOWN = 12
        const val TOP_LIST_SIZE = 5
        const val BIGGEST_ORDERS_SHOWN = 3
        // Fewer than this say nothing about the usual delivery time.
        const val MIN_DELIVERY_SAMPLE = 3
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val MAX_PLAUSIBLE_DELIVERY_DAYS = 365.0
    }
}
