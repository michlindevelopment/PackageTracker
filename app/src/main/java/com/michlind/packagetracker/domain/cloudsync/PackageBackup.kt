package com.michlind.packagetracker.domain.cloudsync

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.michlind.packagetracker.domain.model.ALI_EDITED_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.ALI_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.DestCarrierInfo
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The backup of the packages, received ones included, so the list and the
 * statistics survive a reinstall. Separate from the short summary an
 * assistant reads ([PackageSnapshotBuilder]).
 *
 * It is zipped JSON with its own fixed field names. Left out on purpose:
 * photo files (they live on the phone only), the raw carrier answer, and the
 * local row id, which means nothing on another install.
 */
object PackageBackup {

    /** Raise it when an older app could no longer read the result. */
    const val VERSION = 1

    /** Firestore takes at most 1 MiB in one document. */
    const val MAX_BYTES = 900_000

    /** Thrown for a backup this version of the app cannot read. It must then not be overwritten either. */
    class UnreadableException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /**
     * The packages as bytes. When they do not fit in [maxBytes], received
     * packages keep only their first and last tracking event.
     */
    fun encode(packages: List<TrackedPackage>, maxBytes: Int = MAX_BYTES): ByteArray {
        val full = zip(toJson(packages))
        if (full.size <= maxBytes) return full
        val trimmed = zip(toJson(packages.map { if (it.isReceived) it.copy(events = ends(it.events)) else it }))
        if (trimmed.size > maxBytes) throw IOException("The backup is too large (${trimmed.size} bytes)")
        return trimmed
    }

    fun decode(bytes: ByteArray): List<TrackedPackage> = try {
        val root = JsonParser.parseString(
            GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(Charsets.UTF_8) }
        ).asJsonObject
        val version = root.get("v").asInt
        if (version > VERSION) throw UnreadableException("The backup was made by a newer version of the app")
        root.getAsJsonArray("packages").map { fromJson(it.asJsonObject) }
    } catch (e: UnreadableException) {
        throw e
    } catch (e: Exception) {
        throw UnreadableException("The backup could not be read", e)
    }

    /**
     * Changes when something worth saving changed. The time of the last
     * lookup alone does not count, or every refresh would save it all again.
     */
    fun fingerprint(packages: List<TrackedPackage>): String =
        MessageDigest.getInstance("SHA-256")
            .digest(toJson(packages.map { it.copy(lastUpdated = 0L) }).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** What restoring changes on this phone: rows to add, and rows that get their missing values back. */
    data class Merge(val add: List<TrackedPackage>, val update: List<TrackedPackage>)

    /**
     * Puts [saved] next to what is on the phone already. Nothing on the
     * phone is lost: a package that is there keeps its own values and only
     * gets what it lacks (an AliExpress sync that ran before the sign-in
     * knows no received dates, for example).
     */
    fun merge(local: List<TrackedPackage>, saved: List<TrackedPackage>): Merge {
        val left = local.toMutableList()
        val add = mutableListOf<TrackedPackage>()
        val update = mutableListOf<TrackedPackage>()
        for (pkg in saved) {
            // Each row matches once: two equal parcels stay two.
            val index = left.indexOfFirst { isSame(it, pkg) }
            if (index < 0) {
                add += pkg
            } else {
                val here = left.removeAt(index)
                val filled = fill(here, pkg)
                if (filled != here) update += filled
            }
        }
        return Merge(add, update)
    }

    private fun isSame(a: TrackedPackage, b: TrackedPackage): Boolean {
        val orderA = orderOf(a)
        val orderB = orderOf(b)
        if (orderA != null || orderB != null) return orderA == orderB
        // Added by hand: no order to go by.
        return a.name == b.name && a.trackingNumber == b.trackingNumber &&
            (a.trackingNumber.isNotBlank() || a.createdAt == b.createdAt)
    }

    // An AliExpress order the user edited is still the same order.
    private fun orderOf(pkg: TrackedPackage): String? = pkg.externalOrderId?.takeIf { it.isNotBlank() }?.let {
        if (it.startsWith(ALI_EDITED_ORDER_PREFIX)) ALI_ORDER_PREFIX + it.removePrefix(ALI_EDITED_ORDER_PREFIX) else it
    }

    private fun fill(here: TrackedPackage, saved: TrackedPackage): TrackedPackage {
        val basic = here.copy(
            isReceived = here.isReceived || saved.isReceived,
            receivedAt = if (here.receivedAt > 0L) here.receivedAt else saved.receivedAt.takeIf { saved.isReceived } ?: 0L,
            createdAt = if (here.createdAt > 0L) here.createdAt else saved.createdAt,
            priceAmount = here.priceAmount ?: saved.priceAmount,
            priceCurrency = if (here.priceAmount != null) here.priceCurrency else saved.priceCurrency,
            storeName = here.storeName ?: saved.storeName,
            aliUrl = here.aliUrl ?: saved.aliUrl,
            orderNumber = here.orderNumber ?: saved.orderNumber,
            localTrackingNumber = here.localTrackingNumber ?: saved.localTrackingNumber,
            assistantEvents = here.assistantEvents.ifEmpty { saved.assistantEvents }
        )
        // Received packages are never looked up again, so their history can only come from here.
        if (here.events.isNotEmpty() || saved.events.isEmpty() || here.trackingNumber != saved.trackingNumber) return basic
        return basic.copy(
            events = saved.events,
            lastEvent = saved.lastEvent,
            status = saved.status,
            statusDescription = saved.statusDescription,
            daysInTransit = here.daysInTransit ?: saved.daysInTransit,
            originCountry = here.originCountry ?: saved.originCountry,
            destCountry = here.destCountry ?: saved.destCountry,
            progressRate = here.progressRate ?: saved.progressRate,
            destCarrier = here.destCarrier ?: saved.destCarrier
        )
    }

    private fun ends(events: List<TrackingEvent>): List<TrackingEvent> =
        if (events.size <= 2) events else listOf(events.first(), events.last())

    private fun toJson(packages: List<TrackedPackage>): String {
        val list = JsonArray()
        // Oldest row first: restored in this order they keep their place in the lists.
        packages.sortedBy { it.id }.forEach { list.add(toJson(it)) }
        return JsonObject().apply {
            addProperty("v", VERSION)
            add("packages", list)
        }.toString()
    }

    private fun toJson(pkg: TrackedPackage) = JsonObject().apply {
        addProperty("tracking", pkg.trackingNumber)
        addProperty("name", pkg.name)
        addProperty("status", pkg.status.name)
        addProperty("status_text", pkg.statusDescription)
        addProperty("updated_at", pkg.lastUpdated)
        addProperty("received", pkg.isReceived)
        addProperty("received_at", pkg.receivedAt)
        addProperty("created_at", pkg.createdAt)
        addProperty("items", pkg.itemCount)
        // A null is left out.
        pkg.lastEvent?.let { add("last_event", toJson(it)) }
        if (pkg.events.isNotEmpty()) add("events", toJsonEvents(pkg.events))
        if (pkg.assistantEvents.isNotEmpty()) add("assistant_events", toJsonEvents(pkg.assistantEvents))
        pkg.estimatedDeliveryTime?.let { addProperty("eta", it) }
        pkg.daysInTransit?.let { addProperty("days", it) }
        pkg.originCountry?.let { addProperty("origin", it) }
        pkg.destCountry?.let { addProperty("destination", it) }
        pkg.externalOrderId?.let { addProperty("order", it) }
        pkg.progressRate?.takeIf { it.isFinite() }?.let { addProperty("progress", it) }
        pkg.localTrackingNumber?.let { addProperty("local_tracking", it) }
        pkg.priceAmount?.takeIf { it.isFinite() }?.let { addProperty("price", it) }
        pkg.priceCurrency?.let { addProperty("currency", it) }
        pkg.storeName?.let { addProperty("store", it) }
        pkg.aliUrl?.let { addProperty("url", it) }
        pkg.orderNumber?.let { addProperty("order_number", it) }
        pkg.carrierStatus?.let { addProperty("carrier_status", it.name) }
        pkg.destCarrier?.let { courier ->
            add("courier", JsonObject().apply {
                addProperty("name", courier.name)
                courier.phone?.let { addProperty("phone", it) }
                courier.url?.let { addProperty("url", it) }
                courier.email?.let { addProperty("email", it) }
            })
        }
    }

    private fun toJsonEvents(events: List<TrackingEvent>) = JsonArray().apply { events.forEach { add(toJson(it)) } }

    private fun toJson(event: TrackingEvent) = JsonObject().apply {
        addProperty("at", event.time)
        addProperty("at_text", event.timeStr)
        addProperty("text", event.description)
        addProperty("standard", event.standardDescription)
        addProperty("code", event.actionCode)
        event.groupDescription?.let { addProperty("group", it) }
        event.groupCurrentIconUrl?.let { addProperty("icon", it) }
        event.groupHistoryIconUrl?.let { addProperty("icon_past", it) }
        event.reportedStatus?.let { addProperty("reported", it) }
        if (event.reportedTimeKnown) addProperty("time_known", true)
    }

    private fun fromJson(o: JsonObject): TrackedPackage = TrackedPackage(
        id = 0,
        trackingNumber = o.text("tracking").orEmpty(),
        name = o.text("name").orEmpty(),
        photoUri = null,
        status = statusOf(o.text("status")) ?: PackageStatus.UNKNOWN,
        statusDescription = o.text("status_text").orEmpty(),
        lastEvent = o.value("last_event")?.let { eventFromJson(it.asJsonObject) },
        events = o.events("events"),
        lastUpdated = o.value("updated_at")?.asLong ?: 0L,
        isReceived = o.value("received")?.asBoolean ?: false,
        createdAt = o.value("created_at")?.asLong ?: 0L,
        estimatedDeliveryTime = o.value("eta")?.asLong,
        daysInTransit = o.text("days"),
        originCountry = o.text("origin"),
        destCountry = o.text("destination"),
        externalOrderId = o.text("order"),
        progressRate = o.value("progress")?.asFloat,
        destCarrier = o.value("courier")?.asJsonObject?.let {
            DestCarrierInfo(it.text("name").orEmpty(), it.text("phone"), it.text("url"), it.text("email"))
        },
        localTrackingNumber = o.text("local_tracking"),
        itemCount = o.value("items")?.asInt ?: 1,
        receivedAt = o.value("received_at")?.asLong ?: 0L,
        priceAmount = o.value("price")?.asDouble,
        priceCurrency = o.text("currency"),
        storeName = o.text("store"),
        aliUrl = o.text("url"),
        assistantEvents = o.events("assistant_events"),
        orderNumber = o.text("order_number"),
        carrierStatus = statusOf(o.text("carrier_status"))
    )

    private fun eventFromJson(o: JsonObject) = TrackingEvent(
        time = o.value("at")?.asLong ?: 0L,
        timeStr = o.text("at_text").orEmpty(),
        description = o.text("text").orEmpty(),
        standardDescription = o.text("standard").orEmpty(),
        actionCode = o.text("code").orEmpty(),
        groupDescription = o.text("group"),
        groupCurrentIconUrl = o.text("icon"),
        groupHistoryIconUrl = o.text("icon_past"),
        reportedStatus = o.text("reported"),
        reportedTimeKnown = o.value("time_known")?.asBoolean ?: false
    )

    private fun JsonObject.value(name: String): JsonElement? = get(name)?.takeUnless { it.isJsonNull }
    private fun JsonObject.text(name: String): String? = value(name)?.asString
    private fun JsonObject.events(name: String): List<TrackingEvent> =
        value(name)?.asJsonArray?.map { eventFromJson(it.asJsonObject) }.orEmpty()

    private fun statusOf(name: String?): PackageStatus? = PackageStatus.entries.firstOrNull { it.name == name }

    private fun zip(text: String): ByteArray = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }.toByteArray()
}
