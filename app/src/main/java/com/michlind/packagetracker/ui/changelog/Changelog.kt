package com.michlind.packagetracker.ui.changelog

/**
 * "What's New" content. Shown once whenever the installed version changes
 * (see the version check in HomeViewModel) — no per-version keying, just edit
 * these items each release. The version number in the popup header comes from
 * the build (BuildConfig.VERSION_NAME).
 *
 * Each item has a [Kind] (rendered as a coloured badge) and a line of text.
 */
object Changelog {

    /** Change type — drives the coloured badge next to each line. */
    enum class Kind(val label: String) {
        NEW("New"),
        IMPROVEMENT("Imp"),
        BUGFIX("Fix")
    }

    data class Item(val kind: Kind, val text: String)

    val ITEMS: List<Item> = listOf(
        Item(Kind.BUGFIX, "Orders you cancel on AliExpress before they ship are now removed from To Ship on your next sync."),
        Item(Kind.BUGFIX, "A package you edited and marked received no longer comes back as a new package after a sync."),
        Item(Kind.BUGFIX, "When several orders travel in one parcel and you already marked it received, an order that joins that parcel later now goes straight to Received."),
        Item(Kind.BUGFIX, "Marking a package received while a sync is running is no longer undone by that sync."),
        Item(Kind.BUGFIX, "A package no longer shows as arrived at customs in your country when the import paperwork was only filed in advance.")
    )
}
