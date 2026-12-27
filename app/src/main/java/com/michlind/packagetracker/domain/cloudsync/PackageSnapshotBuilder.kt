package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.ALI_EDITED_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.ALI_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Builds the compact summary of the user's packages that Cloud sync uploads
 * (one document, see docs/cloud-sync.md). Pure Kotlin: no Android, no Firebase.
 *
 * The result is made of plain maps, lists, strings, numbers and booleans only.
 * That is on purpose: the release build renames fields of ordinary classes, so
 * nothing here may be serialized by reflection.
 *
 * Holds what a reader needs to answer "where are my packages": no photos, no
 * full timeline, no raw carrier response.
 */
object PackageSnapshotBuilder {

    const val SCHEMA_VERSION = 1

    /** Received packages stay in the snapshot this long after they were received. */
    const val RECEIVED_KEEP_MS = 14L * 24 * 60 * 60 * 1000

    /** Firestore refuses documents over 1 MiB; stay well under it. */
    const val MAX_BYTES = 500_000

    const val MAX_EVENT_CHARS = 120

    const val SOURCE_ALIEXPRESS = "aliexpress"
    const val SOURCE_MANUAL = "manual"
    const val SOURCE_ASSISTANT = "assistant"

    /**
     * @param packages every package the app holds; the ones that do not belong
     *   in the snapshot are filtered out here.
     * @param zone time zone used for the date-only `eta` field.
     * @param maxBytes size budget, see [MAX_BYTES].
     */
    fun build(
        packages: List<TrackedPackage>,
        nowMs: Long,
        appVersion: String,
        zone: ZoneId = ZoneOffset.UTC,
        maxBytes: Int = MAX_BYTES
    ): Map<String, Any> {
        val active = packages
            .filter { !it.isReceived }
            .sortedWith(compareByDescending<TrackedPackage> { it.lastUpdated }.thenByDescending { it.id })
        // Newest received first, so trimming for size drops from the end.
        val received = packages
            .filter { it.isReceived && receivedTime(it) >= nowMs - RECEIVED_KEEP_MS }
            .sortedWith(compareByDescending<TrackedPackage> { receivedTime(it) }.thenByDescending { it.id })

        val counts = mapOf(
            "active" to active.size,
            "awaiting_pickup" to active.count { it.status == PackageStatus.AWAITING_PICKUP },
            "received_recent" to received.size
        )

        val entries = (active + received).map { toMap(it, zone) }.toMutableList()
        var size = entries.sumOf { estimateSize(it) }
        var truncated = false
        // Received packages are the least interesting part; drop the oldest
        // ones first. Active packages are never dropped.
        var receivedLeft = received.size
        while (size > maxBytes && receivedLeft > 0) {
            size -= estimateSize(entries.removeAt(entries.lastIndex))
            receivedLeft--
            truncated = true
        }

        return mapOf(
            "v" to SCHEMA_VERSION,
            "generated_at" to iso(nowMs),
            "app_version" to appVersion,
            "counts" to counts,
            "truncated" to truncated,
            "packages" to entries
        )
    }

    /** When the package was received; older rows have no receivedAt, so fall back. */
    private fun receivedTime(pkg: TrackedPackage): Long =
        if (pkg.receivedAt > 0L) pkg.receivedAt else pkg.lastUpdated

    fun toMap(pkg: TrackedPackage, zone: ZoneId = ZoneOffset.UTC): Map<String, Any> {
        val map = LinkedHashMap<String, Any>()
        fun put(key: String, value: Any?) {
            when (value) {
                null -> Unit
                is String -> if (value.isNotBlank()) map[key] = value.trim()
                is Map<*, *> -> if (value.isNotEmpty()) map[key] = value
                else -> map[key] = value
            }
        }

        val orderId = pkg.externalOrderId.orEmpty()
        val fromAli = orderId.startsWith(ALI_ORDER_PREFIX) || orderId.startsWith(ALI_EDITED_ORDER_PREFIX)

        put("id", pkg.id.toString())
        put("name", pkg.name)
        put("tracking", pkg.trackingNumber)
        put("local_tracking", pkg.localTrackingNumber)
        put(
            "source",
            when {
                fromAli -> SOURCE_ALIEXPRESS
                pkg.isFromAssistant -> SOURCE_ASSISTANT
                else -> SOURCE_MANUAL
            }
        )
        if (fromAli) put("order_id", orderId.substringAfter(':'))
        // What the assistant needs to recognise a package it added itself.
        if (pkg.isFromAssistant) {
            put("source_key", pkg.assistantSourceKey)
            put("order_id", pkg.orderNumber)
        }
        put("url", pkg.aliLink)
        put("store", pkg.storeName)
        put("price", pkg.priceAmount?.takeIf { it.isFinite() })
        put("currency", pkg.priceCurrency)
        put("items", pkg.itemCount.coerceAtLeast(1))
        // Only whether there is a photo, so the assistant knows what is missing.
        put("has_photo", pkg.allPhotoUris.any { it.isNotBlank() })
        put("status", pkg.status.name)
        pkg.lastEvent?.let { event ->
            put("last_event", event.description.ifBlank { event.standardDescription }.trim().take(MAX_EVENT_CHARS))
            put("last_event_at", isoOrNull(event.time))
        }
        put("eta", pkg.estimatedDeliveryTime?.takeIf { it > 0L }?.let { date(it, zone) })
        put("days_in_transit", daysInTransit(pkg.daysInTransit))
        put("progress", pkg.progressRate?.takeIf { it.isFinite() }?.let { Math.round(it * 100.0) / 100.0 })
        put("origin", pkg.originCountry)
        put("destination", pkg.destCountry)
        pkg.destCarrier?.let { carrier ->
            val courier = LinkedHashMap<String, Any>()
            carrier.name.trim().takeIf { it.isNotEmpty() }?.let { courier["name"] = it }
            carrier.phone?.trim()?.takeIf { it.isNotEmpty() }?.let { courier["phone"] = it }
            carrier.url?.trim()?.takeIf { it.isNotEmpty() }?.let { courier["site"] = it }
            put("courier", courier)
        }
        put("created_at", isoOrNull(pkg.createdAt))
        put("updated_at", isoOrNull(pkg.lastUpdated))
        put("received", pkg.isReceived)
        if (pkg.isReceived) put("received_at", isoOrNull(pkg.receivedAt))
        return map
    }

    /** "13 days" -> 13. Null when the carrier's text has no number in it. */
    private fun daysInTransit(text: String?): Int? =
        text?.let { Regex("\\d{1,4}").find(it)?.value?.toIntOrNull() }

    private fun iso(epochMs: Long): String =
        DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(epochMs).truncatedTo(ChronoUnit.SECONDS))

    private fun isoOrNull(epochMs: Long): String? = if (epochMs > 0L) iso(epochMs) else null

    private fun date(epochMs: Long, zone: ZoneId): String =
        DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    /**
     * Size of a value roughly the way Firestore counts it: UTF-8 bytes + 1 for
     * strings (field names included), 8 for numbers, 1 for booleans, and the
     * sum of the parts for maps and lists.
     */
    fun estimateSize(value: Any?): Int = when (value) {
        null -> 1
        is String -> utf8Length(value) + 1
        is Boolean -> 1
        is Number -> 8
        is Map<*, *> -> value.entries.sumOf { (k, v) -> utf8Length(k.toString()) + 1 + estimateSize(v) }
        is Iterable<*> -> value.sumOf { estimateSize(it) }
        else -> utf8Length(value.toString()) + 1
    }

    private fun utf8Length(text: String): Int = text.toByteArray(Charsets.UTF_8).size
}
