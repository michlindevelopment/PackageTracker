package com.michlind.packagetracker.domain.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val MOCK_NAME_PREFIX = "Mock — "
const val MOCK_TN_PREFIX = "MOCK"

/** Made by "Add mock packages" in the debug app. Never part of the backup. */
val TrackedPackage.isMock: Boolean
    get() = name.startsWith(MOCK_NAME_PREFIX) || trackingNumber.startsWith(MOCK_TN_PREFIX)

/** Debug only: packages from other stores, with prices and order dates over a few months. */
object MockPackages {

    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun fromOtherStores(now: Long = System.currentTimeMillis()): List<TrackedPackage> = listOf(
        make(now, 1, "Running Shoes", "Amazon", 289.90, orderedDaysAgo = 70, PackageStatus.DELIVERED, statusDaysAgo = 60),
        make(now, 2, "Coffee Grinder", "Amazon", 219.00, orderedDaysAgo = 12, PackageStatus.IN_TRANSIT, statusDaysAgo = 3),
        make(now, 3, "Power Bank", "KSP", 149.00, orderedDaysAgo = 40, PackageStatus.DELIVERED, statusDaysAgo = 36),
        // Waits long enough for the pickup reminder.
        make(now, 4, "Sunscreen", "Super-Pharm", 64.90, orderedDaysAgo = 9, PackageStatus.AWAITING_PICKUP, statusDaysAgo = 4),
        make(now, 5, "Kids Jacket", "Next", 159.00, orderedDaysAgo = 100, PackageStatus.DELIVERED, statusDaysAgo = 88),
        // No price.
        make(now, 6, "Vitamins", "iHerb", null, orderedDaysAgo = 16, PackageStatus.OUT_FOR_DELIVERY, statusDaysAgo = 1),
        // A store the app does not know.
        make(now, 7, "Wooden Toy", "Corner Shop", 45.00, orderedDaysAgo = 130, PackageStatus.DELIVERED, statusDaysAgo = 122)
    )

    private fun make(
        now: Long, number: Int, name: String, store: String, price: Double?,
        orderedDaysAgo: Int, status: PackageStatus, statusDaysAgo: Int
    ): TrackedPackage {
        val events = listOf(
            report(now - statusDaysAgo * DAY_MS, status),
            report(now - orderedDaysAgo * DAY_MS, PackageStatus.ORDER_PLACED)
        )
        val received = status == PackageStatus.DELIVERED
        return TrackedPackage(
            trackingNumber = "${MOCK_TN_PREFIX}300000${number}IL",
            name = MOCK_NAME_PREFIX + name,
            photoUri = null,
            status = status,
            statusDescription = status.displayName,
            lastEvent = events.first(),
            events = emptyList(),
            lastUpdated = now,
            isReceived = received,
            receivedAt = if (received) now - statusDaysAgo * DAY_MS else 0L,
            createdAt = now - orderedDaysAgo * DAY_MS,
            estimatedDeliveryTime = null,
            daysInTransit = null,
            originCountry = null,
            destCountry = "Israel",
            externalOrderId = "${ASSISTANT_ORDER_PREFIX}mock:$number",
            storeName = store,
            priceAmount = price,
            priceCurrency = price?.let { "ILS" },
            assistantEvents = events
        )
    }

    private fun report(time: Long, status: PackageStatus) = TrackingEvent(
        time = time,
        timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(time)),
        description = status.displayName,
        standardDescription = "Reported by your assistant",
        actionCode = ASSISTANT_EVENT_CODE,
        groupDescription = null,
        reportedStatus = status.name,
        reportedTimeKnown = true
    )
}
