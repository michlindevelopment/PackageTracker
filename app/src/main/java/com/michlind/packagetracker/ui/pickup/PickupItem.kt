package com.michlind.packagetracker.ui.pickup

import com.michlind.packagetracker.domain.model.PackageStatus
import com.michlind.packagetracker.domain.model.TrackedPackage
import com.michlind.packagetracker.domain.model.TrackingSms

/**
 * One parcel waiting at a pickup point. Packages that ship together under one
 * tracking number are one parcel, so they share a row (and one SMS).
 */
data class PickupItem(
    val trackingNumber: String,
    val packages: List<TrackedPackage>,
    // Newest SMS mentioning this parcel's tracking number or its local-courier
    // number. Null when none was found (or the SMS plugin isn't set up).
    val lastSms: TrackingSms?
) {
    /** Package to open when the row is tapped; also the stable list key. */
    val id: Long get() = packages.first().id
    val name: String get() = packages.joinToString(", ") { it.name }
}

/** Every tracking number an SMS about [this] package could mention. */
internal fun TrackedPackage.smsNeedles(): List<String> =
    listOfNotNull(
        trackingNumber.takeIf { it.isNotBlank() },
        localTrackingNumber?.takeIf { it.isNotBlank() }
    )

/**
 * Parcels awaiting pickup among [packages], each with its newest SMS from
 * [sms]. Parcels with the most recent SMS come first; those without an SMS
 * follow, most recently updated first.
 */
internal fun buildPickupItems(
    packages: List<TrackedPackage>,
    sms: List<TrackingSms>
): List<PickupItem> =
    packages
        .filter { it.status == PackageStatus.AWAITING_PICKUP && !it.isReceived }
        .groupBy { it.trackingNumber.ifBlank { "id:${it.id}" } }
        .map { (_, group) ->
            val needles = group.flatMap { it.smsNeedles() }.toSet()
            PickupItem(
                trackingNumber = group.first().trackingNumber,
                packages = group.sortedBy { it.name.lowercase() },
                lastSms = sms
                    .filter { it.trackingNumber in needles }
                    .maxByOrNull { it.timestamp }
            )
        }
        .sortedWith(
            compareByDescending<PickupItem> { it.lastSms?.timestamp ?: Long.MIN_VALUE }
                .thenByDescending { item -> item.packages.maxOf { it.lastUpdated } }
        )

/**
 * Text shared for one parcel. WhatsApp renders `*…*` as bold. The SMS body
 * goes in untouched so pickup codes and links survive.
 */
internal fun PickupItem.shareText(): String = buildString {
    append('*').append(name.trim()).append('*')
    val sms = lastSms?.body?.trim().orEmpty()
    if (sms.isNotEmpty()) {
        append('\n').append(sms)
    } else if (trackingNumber.isNotBlank()) {
        append('\n').append("Tracking: ").append(trackingNumber)
    }
}

/** Text shared for the whole list: one block per parcel under a header. */
internal fun List<PickupItem>.shareText(): String =
    if (size == 1) first().shareText()
    else "Packages awaiting pickup ($size)\n\n" +
        joinToString("\n\n") { it.shareText() }
