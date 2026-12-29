package com.michlind.packagetracker.domain.model

/** Words that say nothing about which shop it is: "www.ksp.co.il", "Next Israel". */
private val FILLER = setOf(
    "www", "com", "co", "il", "uk", "de", "org", "net", "online", "israel", "ישראל",
    "shop", "store", "official", "ltd", "inc"
)

private val NOT_A_LETTER = Regex("[^\\p{L}\\p{N}]+")

private fun words(text: String): List<String> =
    text.lowercase(java.util.Locale.ROOT).split(NOT_A_LETTER).filter { it.isNotEmpty() }

/**
 * The shops the app has an icon for. The icon is shown on the package's image
 * in lists; any other shop has none.
 *
 * To add a shop: one entry here, one round picture (`ic_store_...`, 144 px) in
 * `res/drawable-nodpi`, and its line in `StoreMark.kt`. The instructions for
 * the assistant pick up [displayName] by themselves.
 *
 * @property displayName the name the assistant is asked to send in `store`.
 * @property aliases other spellings, compared without case, spaces and punctuation.
 * @property distinctive the name is not an ordinary word, so text may follow it
 *   ("Amazon Marketplace"). Otherwise the whole name has to match, so that
 *   "Next Level Toys" is not taken for Next.
 */
enum class Store(
    val displayName: String,
    private val aliases: List<String> = emptyList(),
    private val distinctive: Boolean = true
) {
    ALIEXPRESS("AliExpress", listOf("Ali Express", "עלי אקספרס", "אלי אקספרס")),
    AMAZON("Amazon", listOf("אמזון")),
    KSP("KSP", listOf("K.S.P", "קיי אס פי")),
    SUPER_PHARM("Super-Pharm", listOf("סופר-פארם")),
    TEMU("Temu", listOf("טמו")),
    SHEIN("Shein", listOf("שיין")),
    TERMINAL_X("Terminal X", listOf("טרמינל איקס")),
    ACE("ACE", listOf("אייס"), distinctive = false),
    MACHSANEI_HASHMAL("Machsanei Hashmal", listOf("Payngo", "מחסני חשמל")),
    EBAY("eBay", listOf("איביי")),
    IHERB("iHerb", listOf("אייהרב")),
    NEXT("Next", listOf("נקסט"), distinctive = false),
    IVORY("Ivory", listOf("אייבורי"), distinctive = false),
    BUG("Bug", listOf("באג"), distinctive = false),
    ZARA("Zara", listOf("זארה")),
    ASOS("ASOS"),
    FOX("Fox", listOf("Fox Home", "פוקס", "פוקס הום"), distinctive = false),
    DECATHLON("Decathlon", listOf("דקטלון")),
    IKEA("IKEA", listOf("איקאה")),
    SHUFERSAL("Shufersal", listOf("שופרסל")),
    BEZEQ("Bezeq", listOf("Bezeq Store", "בזק"));

    private val names: List<List<String>> = (listOf(displayName) + aliases).map(::words)

    private fun matches(name: List<String>): Boolean {
        val whole = name.joinToString("")
        if (names.any { it.joinToString("") == whole }) return true
        // "amazon marketplace": the shop's name first, then whole other words.
        return distinctive && name.indices.any { end ->
            val start = name.take(end + 1).joinToString("")
            names.any { it.joinToString("") == start }
        }
    }

    companion object {
        /** The shop a name stands for, or null when it is none of these. */
        fun fromName(name: String?): Store? {
            val words = words(name.orEmpty()).filter { it !in FILLER }
            if (words.isEmpty()) return null
            return entries.firstOrNull { it.matches(words) }
        }
    }
}

/**
 * The shop this package was bought from, when it is one the app knows.
 *
 * An AliExpress order is known by its order id: its [TrackedPackage.storeName]
 * is the seller, whatever that seller calls itself. For any other package it
 * is the shop's name, or else the first part of the assistant's key for it
 * ("amazon:112-3456789").
 */
val TrackedPackage.store: Store?
    get() {
        val orderId = externalOrderId.orEmpty()
        if (orderId.startsWith(ALI_ORDER_PREFIX) || orderId.startsWith(ALI_EDITED_ORDER_PREFIX)) return Store.ALIEXPRESS
        return Store.fromName(storeName)
            ?: Store.fromName(assistantSourceKey?.takeIf { ':' in it }?.substringBefore(':'))
    }

/** What sits in the corner of a package's image in lists. */
sealed interface PackageMark {
    data class Shop(val store: Store) : PackageMark

    /** Added by the assistant, from a shop without an icon. */
    data object Assistant : PackageMark
}

val TrackedPackage.mark: PackageMark?
    get() = store?.let { PackageMark.Shop(it) } ?: PackageMark.Assistant.takeIf { isFromAssistant }

/**
 * One mark for packages shown under one image: the shop when all of them are
 * from the same one, the robot when they are not and the assistant added any
 * of them, else none.
 */
fun List<TrackedPackage>.commonMark(): PackageMark? {
    val marks = map { it.mark }.distinct()
    return marks.singleOrNull() ?: PackageMark.Assistant.takeIf { any { pkg -> pkg.isFromAssistant } }
}
