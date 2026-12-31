package com.michlind.packagetracker.domain.cloudsync

import com.michlind.packagetracker.domain.model.ALI_EDITED_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.ALI_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.ASSISTANT_EVENT_CODE
import com.michlind.packagetracker.domain.model.ASSISTANT_ORDER_PREFIX
import com.michlind.packagetracker.domain.model.DestCarrierInfo
import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingEvent
import com.michlind.packagetracker.util.Money
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Locale

/*
 * Packages from the user's assistant: adding a package it found (in a shop's
 * or courier's email) and updating a package's tracking. Everything in this
 * file is pure Kotlin so the decisions are covered by unit tests.
 *
 * The cloud rules check the shape of a request; the phone checks it again
 * here and decides. Nothing is ever guessed: a request that is not exactly
 * right is rejected with a reason.
 */

/** Something the owner can switch on for the assistant, beyond reading. */
enum class AssistantAbility(
    /** The command type this ability allows. */
    val commandType: String,
    /** The flag in the link document's abilities that grants it. */
    val linkField: String
) {
    /** May ask the phone to set a package's local courier tracking number. */
    SET_LOCAL_TRACKING("set_local_tracking", "can_set_local_tracking"),

    /** May add a package it found. */
    ADD_PACKAGE("add_package", "can_add_package"),

    /** May update the tracking of an existing package. */
    UPDATE_TRACKING("update_tracking", "can_update_tracking");

    companion object {
        fun ofCommandType(type: String?): AssistantAbility? = entries.firstOrNull { it.commandType == type }
    }
}

/** Defaults the owner has not decided on yet live here, in one place. */
object AssistantDefaults {
    /**
     * "Ask me before adding". Off: a package the assistant adds appears at
     * once, with Undo. On: it waits in the approval list.
     */
    const val ASK_BEFORE_ADDING = false
}

/** What an order cost: [currency] is a three-letter code such as "ILS". */
data class AssistantPrice(val amount: Double, val currency: String)

/** A checked "add this package" request. Every text is already cleaned. */
data class AddPackageRequest(
    val name: String,
    val sourceKey: String,
    val tracking: String? = null,
    val localTracking: String? = null,
    val orderId: String? = null,
    val store: String? = null,
    val courier: String? = null,
    val status: PackageStatus? = null,
    val eventText: String? = null,
    val eventAtMs: Long? = null,
    val etaMs: Long? = null,
    /** Where a picture of the product can be fetched. Checked when it is fetched. */
    val imageUrl: String? = null,
    val price: AssistantPrice? = null
) {
    /** Flat text form, stored while the request waits for approval. */
    fun toFields(): Map<String, String> = buildMap {
        put("name", name)
        put("source_key", sourceKey)
        tracking?.let { put("tracking", it) }
        localTracking?.let { put("local_tracking", it) }
        orderId?.let { put("order_id", it) }
        store?.let { put("store", it) }
        courier?.let { put("courier", it) }
        status?.let { put("package_status", it.name) }
        eventText?.let { put("event_text", it) }
        eventAtMs?.let { put("event_at", it.toString()) }
        etaMs?.let { put("eta", it.toString()) }
        imageUrl?.let { put("image_url", it) }
        price?.let {
            put("price", it.amount.toString())
            put("currency", it.currency)
        }
    }

    companion object {
        fun fromFields(fields: Map<String, String>): AddPackageRequest? {
            val name = fields["name"] ?: return null
            val sourceKey = fields["source_key"] ?: return null
            return AddPackageRequest(
                name = name,
                sourceKey = sourceKey,
                tracking = fields["tracking"],
                localTracking = fields["local_tracking"],
                orderId = fields["order_id"],
                store = fields["store"],
                courier = fields["courier"],
                status = fields["package_status"]?.let { runCatching { PackageStatus.valueOf(it) }.getOrNull() },
                eventText = fields["event_text"],
                eventAtMs = fields["event_at"]?.toLongOrNull(),
                etaMs = fields["eta"]?.toLongOrNull(),
                imageUrl = fields["image_url"],
                price = fields["price"]?.toDoubleOrNull()
                    ?.let { amount -> fields["currency"]?.let { AssistantPrice(amount, it) } }
            )
        }
    }
}

/** A checked "update this package's tracking" request. */
data class UpdateTrackingRequest(
    val packageId: Long,
    val tracking: String? = null,
    val localTracking: String? = null,
    val courier: String? = null,
    val status: PackageStatus? = null,
    val eventText: String? = null,
    val eventAtMs: Long? = null,
    val etaMs: Long? = null,
    /** Where a picture of the product can be fetched. Checked when it is fetched. */
    val imageUrl: String? = null,
    val price: AssistantPrice? = null
)

sealed interface AssistantDecision {
    data class Add(val request: AddPackageRequest) : AssistantDecision
    data class Update(val request: UpdateTrackingRequest, val pkg: TrackedPackage) : AssistantDecision

    /** [existingPackageId]: for a duplicate, the package that is already there. */
    data class Reject(val reason: String, val existingPackageId: Long? = null) : AssistantDecision
}

/** What a request is checked against. */
data class AssistantContext(
    /** An assistant is connected: the requests were read from under its key. */
    val connected: Boolean,
    /** The abilities that are switched on right now. */
    val abilities: Set<AssistantAbility>,
    val nowMs: Long,
    /** Every package on the phone, received ones included. */
    val packages: List<TrackedPackage>,
    /** Source keys used before (lower case) and the package each one made, even if it is gone. */
    val seenSourceKeys: Map<String, Long>
)

/** Cleaning of text that came from outside (an email, through the assistant). */
object AssistantText {

    private val WHITESPACE = Regex("\\s+")
    private val URL = Regex("(?i)(://|www\\.|\\b[a-z0-9-]+\\.[a-z]{2,}/\\S)")

    /**
     * Plain text only: line breaks and tabs become spaces, control characters
     * and invisible formatting characters (zero-width, text-direction
     * overrides) are removed, runs of spaces collapse.
     */
    fun clean(raw: String): String {
        val out = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                ch == '\n' || ch == '\r' || ch == '\t' -> out.append(' ')
                Character.isISOControl(ch) -> Unit
                Character.getType(ch) == Character.FORMAT.toInt() -> Unit
                // Line and paragraph separators.
                ch == '\u2028' || ch == '\u2029' -> out.append(' ')
                else -> out.append(ch)
            }
        }
        return out.toString().replace(WHITESPACE, " ").trim()
    }

    /** A link has no place in a package name or a status line. */
    fun containsUrl(text: String): Boolean = URL.containsMatchIn(text)
}

object AssistantCommandValidator {

    const val TYPE_ADD_PACKAGE = "add_package"
    const val TYPE_UPDATE_TRACKING = "update_tracking"

    const val REASON_DUPLICATE = "duplicate"
    const val REASON_TRACKING_LOCKED = "tracking_locked"
    /** AliExpress or the owner set that price. */
    const val REASON_PRICE_LOCKED = "price_locked"
    const val REASON_PACKAGE_RECEIVED = "package_received"
    const val REASON_NOTHING_TO_CHANGE = "nothing_to_change"
    const val REASON_INVALID_NAME = "invalid_name"
    const val REASON_INVALID_SOURCE_KEY = "invalid_source_key"
    const val REASON_INVALID_TRACKING = "invalid_tracking"
    const val REASON_INVALID_LOCAL_TRACKING = "invalid_local_tracking"
    const val REASON_INVALID_ORDER_ID = "invalid_order_id"
    const val REASON_INVALID_STORE = "invalid_store"
    const val REASON_INVALID_COURIER = "invalid_courier"
    const val REASON_INVALID_STATUS = "invalid_status"
    const val REASON_INVALID_EVENT_TEXT = "invalid_event_text"
    const val REASON_INVALID_EVENT_AT = "invalid_event_at"
    const val REASON_INVALID_ETA = "invalid_eta"
    const val REASON_INVALID_PRICE = "invalid_price"
    const val REASON_INVALID_CURRENCY = "invalid_currency"
    /** The owner declined it in the approval list. */
    const val REASON_DECLINED = "declined"

    const val MAX_NAME = 120
    const val MIN_SOURCE_KEY = 3
    const val MAX_SOURCE_KEY = 120
    const val MAX_SHORT_TEXT = 60
    const val MAX_EVENT_TEXT = 200
    /** No order costs more, in any currency; a bigger number is a mistake. */
    const val MAX_PRICE = 10_000_000.0

    private const val DAY_MS = 24L * 60 * 60 * 1000
    /** An update older than a year is not news; one from the future is a mistake. */
    const val EVENT_MAX_AGE_MS = 365 * DAY_MS
    const val EVENT_MAX_AHEAD_MS = DAY_MS
    const val ETA_MAX_AGE_MS = 30 * DAY_MS
    const val ETA_MAX_AHEAD_MS = 365 * DAY_MS

    /** The statuses an assistant may report. Not "not sent yet", not "unknown". */
    val STATUSES: List<PackageStatus> = listOf(
        PackageStatus.ORDER_PLACED,
        PackageStatus.SHIPPED,
        PackageStatus.IN_TRANSIT,
        PackageStatus.CUSTOMS,
        PackageStatus.ARRIVING,
        PackageStatus.OUT_FOR_DELIVERY,
        PackageStatus.AWAITING_PICKUP,
        PackageStatus.DELIVERED,
        PackageStatus.EXCEPTION
    )

    private val PACKAGE_ID = Regex("^[0-9]{1,18}$")
    private const val MAX_IMAGE_URL = 1000
    private val CURRENCY = Regex("^[A-Z]{3}$")

    fun validate(command: CloudCommand, context: AssistantContext): AssistantDecision {
        val ability = when (command.type) {
            TYPE_ADD_PACKAGE -> AssistantAbility.ADD_PACKAGE
            TYPE_UPDATE_TRACKING -> AssistantAbility.UPDATE_TRACKING
            else -> return AssistantDecision.Reject(CloudCommandValidator.REASON_UNKNOWN_TYPE)
        }
        // The security rules already check the ability; checking again means
        // a loosened rule or a switch flipped a moment ago cannot change
        // local data.
        if (!context.connected || ability !in context.abilities) {
            return AssistantDecision.Reject(CloudCommandValidator.REASON_SENDER_NOT_ALLOWED)
        }
        return if (ability == AssistantAbility.ADD_PACKAGE) validateAdd(command, context)
        else validateUpdate(command, context)
    }

    private fun validateAdd(command: CloudCommand, context: AssistantContext): AssistantDecision {
        val fields = when (val read = readFields(command, context.nowMs)) {
            is Fields.Bad -> return AssistantDecision.Reject(read.reason)
            is Fields.Ok -> read
        }
        val name = command.text["name"]?.let(AssistantText::clean).orEmpty()
        if (name.isEmpty() || name.length > MAX_NAME || AssistantText.containsUrl(name)) {
            return AssistantDecision.Reject(REASON_INVALID_NAME)
        }
        val sourceKey = command.text["source_key"]?.let(AssistantText::clean).orEmpty().lowercase(Locale.ROOT)
        if (sourceKey.length !in MIN_SOURCE_KEY..MAX_SOURCE_KEY || AssistantText.containsUrl(sourceKey)) {
            return AssistantDecision.Reject(REASON_INVALID_SOURCE_KEY)
        }
        val orderId = when (val t = shortText(command, "order_id")) {
            is Text.Bad -> return AssistantDecision.Reject(REASON_INVALID_ORDER_ID)
            is Text.Ok -> t.value
        }
        val store = when (val t = shortText(command, "store")) {
            is Text.Bad -> return AssistantDecision.Reject(REASON_INVALID_STORE)
            is Text.Ok -> t.value
        }
        val request = AddPackageRequest(
            name = name,
            sourceKey = sourceKey,
            tracking = fields.tracking,
            localTracking = fields.localTracking,
            orderId = orderId,
            store = store,
            courier = fields.courier,
            status = fields.status,
            eventText = fields.eventText,
            eventAtMs = fields.eventAtMs,
            etaMs = fields.etaMs,
            imageUrl = imageUrl(command),
            price = fields.price
        )
        return checkAdd(request, context)
    }

    /**
     * The duplicate check of an add, by itself: it runs again when the owner
     * approves a request that waited, because things may have changed.
     */
    fun checkAdd(request: AddPackageRequest, context: AssistantContext): AssistantDecision {
        context.seenSourceKeys[request.sourceKey]?.let {
            return AssistantDecision.Reject(REASON_DUPLICATE, it)
        }
        context.packages.firstOrNull { it.assistantSourceKey?.lowercase(Locale.ROOT) == request.sourceKey }?.let {
            return AssistantDecision.Reject(REASON_DUPLICATE, it.id)
        }
        ownerOfNumber(listOfNotNull(request.tracking, request.localTracking), context.packages, exceptId = null)?.let {
            return AssistantDecision.Reject(REASON_DUPLICATE, it.id)
        }
        request.orderId?.let { orderId ->
            context.packages.firstOrNull { aliOrderId(it) == orderId }?.let {
                return AssistantDecision.Reject(REASON_DUPLICATE, it.id)
            }
        }
        return AssistantDecision.Add(request)
    }

    private fun validateUpdate(command: CloudCommand, context: AssistantContext): AssistantDecision {
        val rawId = command.packageId?.trim().orEmpty()
        if (!PACKAGE_ID.matches(rawId)) {
            return AssistantDecision.Reject(CloudCommandValidator.REASON_INVALID_PACKAGE_ID)
        }
        val fields = when (val read = readFields(command, context.nowMs)) {
            is Fields.Bad -> return AssistantDecision.Reject(read.reason)
            is Fields.Ok -> read
        }
        // A status line needs its time; without it the timeline would lie.
        if (fields.eventText != null && fields.eventAtMs == null) {
            return AssistantDecision.Reject(REASON_INVALID_EVENT_AT)
        }
        val pkg = context.packages.firstOrNull { it.id == rawId.toLong() }
            ?: return AssistantDecision.Reject(CloudCommandValidator.REASON_UNKNOWN_PACKAGE)
        // A received package is finished, but what it cost may still be added.
        val onlyPrice = fields.price != null && fields.copy(price = null, eventAtMs = null) == NO_FIELDS &&
            imageUrl(command) == null
        if (pkg.isReceived && !onlyPrice) return AssistantDecision.Reject(REASON_PACKAGE_RECEIVED)

        // Saying again what is already there changes nothing.
        val tracking = fields.tracking?.takeUnless { it.equals(pkg.trackingNumber, ignoreCase = true) }
        val localTracking = fields.localTracking
            ?.takeUnless { it.equals(pkg.localTrackingNumber, ignoreCase = true) }
        if (tracking != null && isFromAliExpress(pkg)) {
            // AliExpress owns that number; the import keeps it right.
            return AssistantDecision.Reject(REASON_TRACKING_LOCKED)
        }
        val price = fields.price?.takeUnless {
            it.amount == pkg.priceAmount && it.currency == Money.canonical(pkg.priceCurrency)
        }
        if (price != null && pkg.priceAmount != null && !pkg.isFromAssistant) {
            // It came from AliExpress, or the owner typed it.
            return AssistantDecision.Reject(REASON_PRICE_LOCKED)
        }
        ownerOfNumber(listOfNotNull(tracking, localTracking), context.packages, exceptId = pkg.id)?.let {
            return AssistantDecision.Reject(REASON_DUPLICATE, it.id)
        }
        val request = UpdateTrackingRequest(
            packageId = pkg.id,
            tracking = tracking,
            localTracking = localTracking,
            courier = fields.courier?.takeUnless { it == pkg.destCarrier?.name },
            status = fields.status,
            eventText = fields.eventText,
            eventAtMs = fields.eventAtMs,
            etaMs = fields.etaMs?.takeUnless { it == pkg.estimatedDeliveryTime },
            imageUrl = imageUrl(command),
            price = price
        )
        val changesSomething = request.tracking != null || request.localTracking != null ||
            request.courier != null || request.status != null || request.eventText != null ||
            request.etaMs != null || request.imageUrl != null || request.price != null
        if (!changesSomething) return AssistantDecision.Reject(REASON_NOTHING_TO_CHANGE)
        return AssistantDecision.Update(request, pkg)
    }

    // --- shared field checks -------------------------------------------------

    private sealed interface Fields {
        data class Bad(val reason: String) : Fields
        data class Ok(
            val tracking: String?,
            val localTracking: String?,
            val courier: String?,
            val status: PackageStatus?,
            val eventText: String?,
            val eventAtMs: Long?,
            val etaMs: Long?,
            val price: AssistantPrice?
        ) : Fields
    }

    private val NO_FIELDS = Fields.Ok(null, null, null, null, null, null, null, null)

    private sealed interface Text {
        data object Bad : Text
        data class Ok(val value: String?) : Text
    }

    /** The fields "add" and "update" have in common. */
    private fun readFields(command: CloudCommand, nowMs: Long): Fields {
        val tracking = command.text["tracking"]?.trim()
        if (tracking != null && !CloudCommandValidator.isValidValue(tracking)) {
            return Fields.Bad(REASON_INVALID_TRACKING)
        }
        val localTracking = command.text["local_tracking"]?.trim()
        if (localTracking != null && !CloudCommandValidator.isValidValue(localTracking)) {
            return Fields.Bad(REASON_INVALID_LOCAL_TRACKING)
        }
        val courier = when (val t = shortText(command, "courier")) {
            is Text.Bad -> return Fields.Bad(REASON_INVALID_COURIER)
            is Text.Ok -> t.value
        }
        val status = command.text["package_status"]?.let { raw ->
            STATUSES.firstOrNull { it.name == raw } ?: return Fields.Bad(REASON_INVALID_STATUS)
        }
        val eventText = command.text["event_text"]?.let(AssistantText::clean)
        if (eventText != null &&
            (eventText.isEmpty() || eventText.length > MAX_EVENT_TEXT || AssistantText.containsUrl(eventText))
        ) {
            return Fields.Bad(REASON_INVALID_EVENT_TEXT)
        }
        val eventAt = command.times["event_at"]
        if (eventAt != null && eventAt !in (nowMs - EVENT_MAX_AGE_MS)..(nowMs + EVENT_MAX_AHEAD_MS)) {
            return Fields.Bad(REASON_INVALID_EVENT_AT)
        }
        val eta = command.times["eta"]
        if (eta != null && eta !in (nowMs - ETA_MAX_AGE_MS)..(nowMs + ETA_MAX_AHEAD_MS)) {
            return Fields.Bad(REASON_INVALID_ETA)
        }
        // A price sent as text counts as wrong, not as missing. The amount and
        // its currency only mean something together.
        val rawPrice = command.numbers["price"]
        val rawCurrency = command.text["currency"]?.trim()
        val price = if (rawPrice == null && rawCurrency == null && "price" !in command.text) null else {
            val amount = rawPrice?.takeIf { it > 0.0 && it <= MAX_PRICE }
                ?.let { Math.round(it * 100) / 100.0 }
                ?.takeIf { it > 0.0 }
                ?: return Fields.Bad(REASON_INVALID_PRICE)
            val currency = rawCurrency?.takeIf(::isCurrency) ?: return Fields.Bad(REASON_INVALID_CURRENCY)
            AssistantPrice(amount, currency)
        }
        return Fields.Ok(tracking, localTracking, courier, status, eventText, eventAt, eta, price)
    }

    private fun isCurrency(code: String): Boolean =
        CURRENCY.matches(code) && runCatching { Currency.getInstance(code) }.isSuccess

    /**
     * The picture address as it was sent. A bad one never rejects the
     * request: the picture is simply not added, and the request says why.
     */
    private fun imageUrl(command: CloudCommand): String? =
        command.text["image_url"]?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_IMAGE_URL)

    private fun shortText(command: CloudCommand, key: String): Text {
        val raw = command.text[key] ?: return Text.Ok(null)
        val value = AssistantText.clean(raw)
        return if (value.isEmpty() || value.length > MAX_SHORT_TEXT || AssistantText.containsUrl(value)) Text.Bad
        else Text.Ok(value)
    }

    /** The package that already carries one of [numbers] as its tracking or local tracking number. */
    private fun ownerOfNumber(numbers: List<String>, packages: List<TrackedPackage>, exceptId: Long?): TrackedPackage? {
        if (numbers.isEmpty()) return null
        return packages.firstOrNull { pkg ->
            pkg.id != exceptId && numbers.any { number ->
                number.equals(pkg.trackingNumber, ignoreCase = true) ||
                    number.equals(pkg.localTrackingNumber, ignoreCase = true)
            }
        }
    }

    fun isFromAliExpress(pkg: TrackedPackage): Boolean {
        val id = pkg.externalOrderId.orEmpty()
        return id.startsWith(ALI_ORDER_PREFIX) || id.startsWith(ALI_EDITED_ORDER_PREFIX)
    }

    private fun aliOrderId(pkg: TrackedPackage): String? =
        pkg.externalOrderId?.takeIf { isFromAliExpress(pkg) }?.substringAfter(':')?.takeIf { it.isNotBlank() }
}

/** How many requests the phone carries out per day. Above that they wait, they are not lost. */
object AssistantRateLimit {
    const val DAILY = 40
    /** The first scan of a mailbox finds a backlog; it gets a larger allowance once. */
    const val FIRST_BATCH = 100
    const val WINDOW_MS = 24L * 60 * 60 * 1000

    /**
     * @param addEnabledAtMs when "add packages" was last switched on, 0 if never.
     * @param handledInWindow requests handled in the last [WINDOW_MS].
     */
    fun remaining(nowMs: Long, addEnabledAtMs: Long, handledInWindow: Int): Int {
        val firstDay = addEnabledAtMs > 0L && nowMs - addEnabledAtMs in 0 until WINDOW_MS
        val limit = if (firstDay) FIRST_BATCH else DAILY
        return (limit - handledInWindow).coerceAtLeast(0)
    }
}

/** Turning a checked request into package data, and back for Undo. */
object AssistantPackages {

    private val TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

    /**
     * After a carrier lookup: should the row keep what the assistant reported?
     * Yes when the carrier returned no events at all. As soon as the carrier
     * has real events it is in charge again, and the assistant's reports only
     * remain as lines in the timeline.
     */
    fun keepAssistantState(hasAssistantReports: Boolean, carrierEventCount: Int): Boolean =
        hasAssistantReports && carrierEventCount == 0

    /**
     * A timeline line for something the assistant reported. [eventAtMs] is
     * when the assistant says it happened; without it, or when it lies in the
     * future, the line is dated [nowMs] and its time counts as not known.
     */
    fun event(
        status: PackageStatus?,
        text: String?,
        eventAtMs: Long?,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): TrackingEvent {
        val timeKnown = eventAtMs != null && eventAtMs <= nowMs
        val atMs = eventAtMs ?: nowMs
        return TrackingEvent(
            time = atMs,
            timeStr = TIME_FORMAT.format(Instant.ofEpochMilli(atMs).atZone(zone)),
            description = text ?: status?.displayName ?: ADDED_LINE,
            standardDescription = REPORTED_BY,
            actionCode = ASSISTANT_EVENT_CODE,
            groupDescription = null,
            reportedStatus = status?.name,
            reportedTimeKnown = timeKnown
        )
    }

    /** The status the assistant gave with [event], if it gave one. */
    fun reportedStatus(event: TrackingEvent): PackageStatus? =
        event.reportedStatus?.let { name -> PackageStatus.entries.firstOrNull { it.name == name } }

    /**
     * How far along a status is: the step of the progress line first, then
     * the order inside the delivery step (arriving, with the local courier,
     * waiting at the pickup point).
     */
    fun rank(status: PackageStatus): Int = status.stepIndex * 10 + when (status) {
        PackageStatus.OUT_FOR_DELIVERY -> 1
        PackageStatus.AWAITING_PICKUP -> 2
        else -> 0
    }

    /**
     * The status to show for a package the carrier tracks. The carrier
     * decides, unless the assistant reported something that is both newer
     * than the carrier's latest event and further along than the carrier's
     * status: the local courier often says "waiting at the pickup point"
     * while the carrier still shows customs. That report then stays until
     * the carrier has an event newer than it.
     *
     * A report without a known time never counts, and neither does a
     * problem (EXCEPTION): those are only lines in the timeline. A problem
     * the carrier reports is never covered up.
     */
    fun shownStatus(
        carrierStatus: PackageStatus,
        carrierLatestMs: Long,
        assistantEvents: List<TrackingEvent>
    ): PackageStatus {
        if (carrierStatus == PackageStatus.EXCEPTION) return carrierStatus
        return assistantEvents
            .filter { it.reportedTimeKnown && it.time > carrierLatestMs }
            .mapNotNull { event ->
                reportedStatus(event)
                    ?.takeIf { it != PackageStatus.EXCEPTION && rank(it) > rank(carrierStatus) }
                    ?.let { event.time to it }
            }
            .maxWithOrNull(compareBy({ it.first }, { rank(it.second) }))
            ?.second
            ?: carrierStatus
    }

    /**
     * The status of a package no carrier tracks: what the newest report
     * that named a status says. An older report never moves it back, and a
     * report without a status leaves it as it is.
     */
    fun untrackedStatus(current: PackageStatus, assistantEvents: List<TrackingEvent>): PackageStatus =
        assistantEvents
            .mapNotNull { event -> reportedStatus(event)?.let { event.time to it } }
            .maxWithOrNull(compareBy({ it.first }, { rank(it.second) }))
            ?.second
            ?: current

    /**
     * [pkg] showing the status its carrier state and the assistant's
     * reports add up to. For a package the carrier tracks it also remembers
     * what the carrier itself said.
     */
    fun withShownStatus(pkg: TrackedPackage): TrackedPackage {
        if (pkg.events.isEmpty()) {
            val status = untrackedStatus(pkg.status, pkg.assistantEvents)
            return if (status == pkg.status) pkg
            else pkg.copy(status = status, statusDescription = status.displayName)
        }
        val carrierStatus = pkg.carrierStatus ?: pkg.status
        val shown = shownStatus(carrierStatus, pkg.events.maxOf { it.time }, pkg.assistantEvents)
        return pkg.copy(status = shown, carrierStatus = carrierStatus)
    }

    fun newPackage(request: AddPackageRequest, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): TrackedPackage {
        val status = request.status ?: PackageStatus.ORDER_PLACED
        val first = event(request.status, request.eventText, request.eventAtMs, nowMs, zone)
        return TrackedPackage(
            trackingNumber = request.tracking.orEmpty(),
            name = request.name,
            photoUri = null,
            status = status,
            statusDescription = status.displayName,
            lastEvent = first,
            events = emptyList(),
            // 0, like an imported package: the next refresh looks it up at once.
            lastUpdated = 0L,
            isReceived = false,
            createdAt = nowMs,
            estimatedDeliveryTime = request.etaMs,
            daysInTransit = null,
            originCountry = null,
            destCountry = null,
            externalOrderId = ASSISTANT_ORDER_PREFIX + request.sourceKey,
            destCarrier = request.courier?.let { DestCarrierInfo(name = it, phone = null, url = null, email = null) },
            localTrackingNumber = request.localTracking,
            storeName = request.store,
            assistantEvents = listOf(first),
            orderNumber = request.orderId,
            priceAmount = request.price?.amount,
            priceCurrency = request.price?.currency
        )
    }

    /**
     * [pkg] with the update applied. What status it then shows is decided
     * by [withShownStatus]: a carrier with events of its own stays in
     * charge unless the report is newer and further along.
     */
    fun applyUpdate(
        pkg: TrackedPackage,
        request: UpdateTrackingRequest,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): TrackedPackage {
        val priced = request.price?.let { pkg.copy(priceAmount = it.amount, priceCurrency = it.currency) } ?: pkg
        // A price alone changes nothing about where the package is.
        if (request == UpdateTrackingRequest(request.packageId, price = request.price)) return priced
        val reported = if (request.status != null || request.eventText != null) {
            event(request.status, request.eventText, request.eventAtMs, nowMs, zone)
        } else null
        val trackingChanged = request.tracking != null
        val assistantEvents = (listOfNotNull(reported) + pkg.assistantEvents).sortedByDescending { it.time }
        return withShownStatus(priced.copy(
            trackingNumber = request.tracking ?: pkg.trackingNumber,
            localTrackingNumber = request.localTracking ?: pkg.localTrackingNumber,
            destCarrier = request.courier?.let { name ->
                (pkg.destCarrier ?: DestCarrierInfo(name = name, phone = null, url = null, email = null))
                    .copy(name = name)
            } ?: pkg.destCarrier,
            estimatedDeliveryTime = request.etaMs ?: pkg.estimatedDeliveryTime,
            assistantEvents = assistantEvents,
            lastEvent = (pkg.events + assistantEvents).maxByOrNull { it.time } ?: pkg.lastEvent,
            // A new tracking number has not been looked up yet.
            lastUpdated = if (trackingChanged) 0L else pkg.lastUpdated
        ))
    }

    // --- Undo ---------------------------------------------------------------

    /** The values an update can touch, as text, for comparing before and after. */
    fun undoState(pkg: TrackedPackage): Map<String, String> = buildMap {
        put(KEY_TRACKING, pkg.trackingNumber)
        put(KEY_LOCAL_TRACKING, pkg.localTrackingNumber.orEmpty())
        put(KEY_COURIER, pkg.destCarrier?.name.orEmpty())
        put(KEY_STATUS, pkg.status.name)
        put(KEY_STATUS_DESCRIPTION, pkg.statusDescription)
        put(KEY_ETA, pkg.estimatedDeliveryTime?.toString().orEmpty())
        put(KEY_PRICE, pkg.priceAmount?.let { "$it ${pkg.priceCurrency.orEmpty()}" }.orEmpty())
        put(KEY_EVENTS, pkg.assistantEvents.joinToString(EVENT_SEPARATOR) { eventId(it) })
    }

    /**
     * Puts back what an update changed. A value goes back only while it is
     * still what the update left there: anything newer (a refresh, the user,
     * a later update) is kept.
     */
    fun undoUpdate(current: TrackedPackage, before: Map<String, String>, after: Map<String, String>): TrackedPackage {
        val now = undoState(current)
        fun restore(key: String): Boolean = before[key] != after[key] && now[key] == after[key]

        val beforeEvents = before[KEY_EVENTS].orEmpty().split(EVENT_SEPARATOR).toSet()
        val added = after[KEY_EVENTS].orEmpty().split(EVENT_SEPARATOR).filter { it.isNotEmpty() && it !in beforeEvents }
        val assistantEvents = current.assistantEvents.filterNot { eventId(it) in added }
        val trackingBack = restore(KEY_TRACKING)
        val courierBack = restore(KEY_COURIER)
        val priceBack = restore(KEY_PRICE)
        val oldPrice = before[KEY_PRICE].orEmpty()
        val restored = current.copy(
            trackingNumber = if (trackingBack) before[KEY_TRACKING].orEmpty() else current.trackingNumber,
            localTrackingNumber = if (restore(KEY_LOCAL_TRACKING)) before[KEY_LOCAL_TRACKING]?.ifEmpty { null }
            else current.localTrackingNumber,
            destCarrier = if (courierBack) {
                before[KEY_COURIER]?.takeIf { it.isNotEmpty() }?.let { current.destCarrier?.copy(name = it) }
            } else current.destCarrier,
            status = if (restore(KEY_STATUS)) {
                runCatching { PackageStatus.valueOf(before[KEY_STATUS].orEmpty()) }.getOrDefault(current.status)
            } else current.status,
            statusDescription = if (restore(KEY_STATUS_DESCRIPTION)) before[KEY_STATUS_DESCRIPTION].orEmpty()
            else current.statusDescription,
            estimatedDeliveryTime = if (restore(KEY_ETA)) before[KEY_ETA]?.toLongOrNull()
            else current.estimatedDeliveryTime,
            priceAmount = if (priceBack) oldPrice.substringBefore(' ').toDoubleOrNull() else current.priceAmount,
            priceCurrency = if (priceBack) oldPrice.substringAfter(' ', "").ifEmpty { null } else current.priceCurrency,
            assistantEvents = assistantEvents,
            lastEvent = (current.events + assistantEvents).maxByOrNull { it.time },
            lastUpdated = if (trackingBack) 0L else current.lastUpdated
        )
        // A report that had moved a carrier-tracked package forward is gone
        // now: show what the carrier and the remaining reports add up to.
        return if (added.isNotEmpty() && restored.events.isNotEmpty() && restored.carrierStatus != null) {
            withShownStatus(restored)
        } else restored
    }

    /**
     * For a line stored before the status was kept with it: marks the lines
     * of [pkg] that [isLine] picks as having reported [status]. The time
     * counts as known when the line is dated clearly before [handledAtMs],
     * the moment the phone received it (a line without a time of its own
     * was dated at that moment). The package then shows what follows.
     */
    fun withReportedStatus(
        pkg: TrackedPackage,
        status: PackageStatus,
        handledAtMs: Long,
        isLine: (TrackingEvent) -> Boolean
    ): TrackedPackage {
        var changed = false
        val events = pkg.assistantEvents.map { event ->
            if (event.reportedStatus == null && isLine(event)) {
                changed = true
                event.copy(
                    reportedStatus = status.name,
                    reportedTimeKnown = event.time < handledAtMs - RECEIVED_SLACK_MS
                )
            } else event
        }
        return if (changed) withShownStatus(pkg.copy(assistantEvents = events)) else pkg
    }

    /** Identifies a line in the Undo record of the update that added it. */
    fun eventId(event: TrackingEvent): String =
        "${event.time}:${event.description.replace(EVENT_SEPARATOR, " ")}"

    const val REPORTED_BY = "Reported by your assistant"
    /** The first line of a package that was added without any status or text. */
    const val ADDED_LINE = "Added by your assistant"

    const val KEY_TRACKING = "tracking"
    const val KEY_LOCAL_TRACKING = "local_tracking"
    const val KEY_COURIER = "courier"
    const val KEY_STATUS = "status"
    const val KEY_STATUS_DESCRIPTION = "status_description"
    const val KEY_ETA = "eta"
    const val KEY_PRICE = "price"
    const val KEY_EVENTS = "events"
    const val EVENT_SEPARATOR = "\u001F"
    private const val RECEIVED_SLACK_MS = 2_000L
}
