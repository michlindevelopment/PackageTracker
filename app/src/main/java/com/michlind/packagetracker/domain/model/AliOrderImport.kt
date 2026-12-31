package com.michlind.packagetracker.domain.model

data class AliOrderImport(
    val orderId: String,
    val name: String,
    val imageUrl: String?,
    val trackingNumber: String?,
    val orderCreatedAt: Long,
    // Visible AliExpress card status, e.g. "Awaiting shipment",
    // "Awaiting delivery", "Order completed". Used to decide whether to mark
    // the package as Not Yet Sent or already received on import.
    val statusText: String? = null,
    // Every item thumbnail on the order card, in display order (the first one
    // equals [imageUrl]). Null when the import script predates multi-item
    // support.
    val imageUrls: List<String>? = null,
    // Number of items in the order as shown on the card. Gson bypasses
    // constructor defaults for this class, so a missing value arrives as 0 —
    // always read it through coerceAtLeast(1).
    val itemCount: Int = 1,
    // Order total as printed on the card ("Total: ₪ 108.40") and the seller's
    // store name. Null when the card didn't show them or the script is older.
    val priceAmount: Double? = null,
    val priceCurrency: String? = null,
    val storeName: String? = null,
    // Product page when the order card links to exactly one product, else null.
    val itemUrl: String? = null,
    // Until when AliExpress refunds the order if it has not arrived; 0 when not read.
    val protectedUntil: Long = 0L
)

/**
 * Everything the import's order tabs showed, sent once listing is done (see
 * finishListing in ali_import.js). [processingFullyListed] is true only when
 * the "Processing" tab was expanded to its last page.
 *
 * Parsed by Gson, which matches JSON keys to field names by reflection. It
 * must stay in this package: the release build only keeps field names here
 * (proguard-rules.pro). Declared elsewhere, R8 renamed the fields and every
 * listing parsed as empty, so cancelled orders were never removed.
 */
data class AliImportListing(
    val orderIds: List<String> = emptyList(),
    val processingFullyListed: Boolean = false
)

/** externalOrderId prefix of a package imported from AliExpress: "ali:<orderId>". */
const val ALI_ORDER_PREFIX = "ali:"

/**
 * Same link, for a package whose tracking number the user typed by hand in
 * the Add/Edit screen. The import still recognises the order, so it is not
 * added a second time, but Full Sync never overwrites its tracking number.
 */
const val ALI_EDITED_ORDER_PREFIX = "ali-edited:"

/**
 * externalOrderId prefix of a package the user's assistant added:
 * "assistant:<source key>". Nothing that looks for "ali:" matches it, so the
 * AliExpress import and Full Sync leave these packages alone.
 */
const val ASSISTANT_ORDER_PREFIX = "assistant:"

/** actionCode of a [TrackingEvent] reported by the assistant, not by the carrier. */
const val ASSISTANT_EVENT_CODE = "ASSISTANT"

/** [REMOVED]: the order was cancelled on AliExpress and its package deleted. */
enum class ImportResult { ADDED, UPGRADED, SKIPPED, FAILED, REMOVED }

/**
 * How the AliExpress importer should treat orders we've already imported.
 *
 *  - [Quick]: skip the per-order tracking-number lookup for orders we've
 *    already enriched (faster). Existing packages keep their tracking number;
 *    only blank tracking numbers ever get filled in.
 *  - [FullSync]: re-read the tracking number for every order, including ones
 *    we've already imported, and overwrite ours if AliExpress now reports a
 *    different value. Used to detect tracking-number changes (e.g. seller
 *    re-shipped under a different label). Slower.
 *
 * A hand-typed tracking number is never overwritten — full sync only updates
 * packages that still carry an `ali:`-prefixed externalOrderId. Typing a
 * tracking number in the Add/Edit screen switches the package to
 * [ALI_EDITED_ORDER_PREFIX], which keeps the order link but opts it out.
 */
enum class AliImportMode { Quick, FullSync }
