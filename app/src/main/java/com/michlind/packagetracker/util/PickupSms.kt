package com.michlind.packagetracker.util

import com.michlind.packagetracker.domain.model.PackageStatus

/**
 * Reads "your parcel is waiting" out of the local courier's SMS.
 *
 * Cainiao only knows what the carriers tell it. A parcel sent with a
 * third-party forwarder gets a trace of generic `COMMON_INTRANSIT` carrier
 * notes that simply stops once the local courier takes over, so the pickup
 * scan never arrives and the package sits at "In Transit" while it is already
 * at the pickup point. The courier's SMS is then the only signal there is.
 *
 * Only messages already matched to the package's tracking number are passed
 * in (see SmsRepository), so a phrase match here cannot pick up an unrelated
 * message.
 */
object PickupSms {

    /** The part of a cached SMS this needs; keeps the logic free of Room types. */
    data class Message(val body: String, val timestamp: Long)

    private enum class Kind { PICKUP, COLLECTED, OTHER }

    // Wording that means "it is at the pickup point, come and get it". Keep
    // these specific: couriers also text "it will be sent to the pickup point"
    // and "do not come to the pickup point yet" while the parcel is abroad.
    private val PICKUP_PHRASES = listOf(
        "ממתין לך", "ממתינה לך", "ממתין לכם", "ממתינה לכם",
        "מחכה לך", "מחכה לכם",
        "ממתין לאיסוף", "ממתינה לאיסוף", "מחכה לאיסוף",
        "ממתין בנקודת", "ממתינה בנקודת",
        "ניתן לאסוף", "מוכן לאיסוף", "מוכנה לאיסוף",
        "ready for pickup", "ready for collection", "ready to be collected",
        "ready to collect", "awaiting pickup", "awaiting collection",
        "available for pickup", "available for collection",
        "waiting for you", "waiting for pickup", "waiting for collection"
    )

    // A later message saying the parcel was handed over ends the wait.
    private val COLLECTED_PHRASES = listOf(
        "נמסר", "נאסף", "was delivered", "has been delivered",
        "was collected", "has been collected", "was picked up", "has been picked up"
    )

    private fun normalize(body: String): String =
        body.lowercase()
            .replace("pick-up", "pickup")
            .replace("pick up", "pickup")
            .replace(Regex("\\s+"), " ")

    private fun kindOf(body: String): Kind {
        val text = normalize(body)
        return when {
            PICKUP_PHRASES.any { it in text } -> Kind.PICKUP
            COLLECTED_PHRASES.any { it in text } -> Kind.COLLECTED
            else -> Kind.OTHER
        }
    }

    /** True when [body] tells the customer the parcel is waiting to be collected. */
    fun isPickupNotice(body: String): Boolean = kindOf(body) == Kind.PICKUP

    /**
     * The status to show for a package whose Cainiao trace says [status], given
     * the SMS matched to it. Returns [PackageStatus.AWAITING_PICKUP] when the
     * newest message that says anything about collection is a pickup notice;
     * otherwise [status] unchanged.
     *
     * Cainiao still wins when it knows more: a delivered parcel stays
     * delivered, and an exception reported after the SMS (returned to sender,
     * say) is not hidden. Later *ordinary* Cainiao events do not cancel the
     * notice, because a forwarder's late "on the way" note says nothing about
     * whether the parcel was collected.
     */
    fun resolve(
        status: PackageStatus,
        latestEventTime: Long,
        messages: List<Message>
    ): PackageStatus {
        if (status == PackageStatus.DELIVERED ||
            status == PackageStatus.AWAITING_PICKUP ||
            status == PackageStatus.NOT_YET_SENT
        ) return status

        val decisive = messages
            .map { it to kindOf(it.body) }
            .filter { it.second != Kind.OTHER }
            .maxByOrNull { it.first.timestamp }
            ?: return status
        if (decisive.second != Kind.PICKUP) return status
        if (status == PackageStatus.EXCEPTION && latestEventTime > decisive.first.timestamp) {
            return status
        }
        return PackageStatus.AWAITING_PICKUP
    }
}
