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
        Item(Kind.NEW, "When the local courier texts you that a package is waiting, it now shows as Awaiting Pickup, even if the tracking itself never updates. Needs the SMS plugin."),
        Item(Kind.NEW, "You get a notification when a pickup text moves a package to Awaiting Pickup."),
        Item(Kind.IMPROVEMENT, "Syncing is faster and asks for the Cainiao verification less often: all packages are now checked in one request."),
        Item(Kind.IMPROVEMENT, "The AliExpress import finishes sooner."),
        Item(Kind.IMPROVEMENT, "Sorting by arriving soonest now goes by how far along each package is.")
    )
}
