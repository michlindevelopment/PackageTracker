package com.michlind.packagetracker.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "packages",
    indices = [Index(value = ["externalOrderId"], unique = false)]
)
data class PackageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackingNumber: String,
    val name: String,
    val photoUri: String?,
    val status: String,
    val statusDescription: String,
    val lastEventDescription: String,
    val lastEventTime: Long,
    val lastUpdated: Long,
    val isReceived: Boolean,
    val createdAt: Long,
    val eventsJson: String,
    val estimatedDeliveryTime: Long?,
    val daysInTransit: String?,
    val originCountry: String?,
    val destCountry: String?,
    val externalOrderId: String? = null,
    // Cainiao's `processInfo.progressRate` — 0.0..1.0 across the four
    // origin → destination-country → destination-city → delivered checkpoints.
    val progressRate: Float? = null,
    val destCarrierName: String? = null,
    val destCarrierPhone: String? = null,
    val destCarrierUrl: String? = null,
    val destCarrierEmail: String? = null,
    // User-supplied tracking number for the destination courier (e.g. the
    // Israel Post / local-carrier handover number printed on a delivery SMS).
    // Used only as an extra needle for the SMS inbox scan, alongside the
    // Cainiao tracking number.
    val localTrackingNumber: String? = null,
    // Last raw Cainiao API response (serialized JSON of CainiaoResponse).
    // Only used by the hidden debug screen reachable via 5-tap on the
    // Shipping Progress card. Nullable for packages that have never been
    // refreshed (or for "To Ship" rows with no real TN).
    val rawApiJson: String? = null,
    // Number of items in the order (>1 for an AliExpress multi-item order).
    @ColumnInfo(defaultValue = "1") val itemCount: Int = 1,
    // JSON array of local image URIs, one per item thumbnail, or null.
    val itemPhotosJson: String? = null,
    // Epoch ms of the moment the package moved to Received; 0 = unknown.
    @ColumnInfo(defaultValue = "0") val receivedAt: Long = 0L,
    val priceAmount: Double? = null,
    val priceCurrency: String? = null,
    val storeName: String? = null,
    val aliUrl: String? = null,
    // JSON list of TrackingEvent the user's assistant reported. Separate from
    // eventsJson, which every Cainiao refresh replaces.
    val assistantEventsJson: String? = null,
    // The shop's order number of a package the assistant added.
    val orderNumber: String? = null,
    // What the carrier itself last said (a PackageStatus name), kept because
    // `status` may show something newer that the assistant reported.
    val carrierStatus: String? = null,
    // The photo an assistant request put there. While photoUri equals it,
    // the photo is the assistant's and a newer one may replace it.
    val assistantPhotoUri: String? = null
)
