package com.michlind.packagetracker.ui.changelog

/**
 * "What's New" content. Shown once whenever the installed version changes
 * (see the version check in HomeViewModel) — no per-version keying, just edit
 * these items each release. The version number in the popup header comes from
 * the build (BuildConfig.VERSION_NAME).
 *
 * Each item has a [Kind] (rendered as a coloured badge) and a line of text.
 * Keep them in the order of [Kind]: new, improvements, fixes.
 */
object Changelog {

    /** Change type — drives the coloured badge next to each line. */
    enum class Kind(val label: String) {
        NEW("New"),
        IMPROVEMENT("Imp"),
        BUGFIX("Fix")
    }

    /**
     * Optional: shows the item as a large card with a picture at the top of
     * the screen instead of a plain row. For the one big thing of a release;
     * a release without one looks as before.
     */
    data class Highlight(val title: String, val note: String, val action: String)

    data class Item(val kind: Kind, val text: String, val highlight: Highlight? = null)

    val ITEMS: List<Item> = listOf(
        Item(
            Kind.NEW,
            "Connect your own AI assistant. It can see your packages, add new ones and update their tracking.",
            highlight = Highlight(
                title = "Personal Assistant",
                note = "Optional. Off until you set it up.",
                action = "Set it up"
            )
        ),
        Item(Kind.NEW, "The app is now called Boxi, with a new icon."),
        Item(Kind.NEW, "Sign in with Google from the side menu to save your packages online. They come back after a reinstall."),
        Item(Kind.NEW, "Your assistant now updates its instructions by itself. Already connected? Copy the prompt from Personal Assistant and paste it to your AI one last time. Your key stays the same."),
        Item(Kind.NEW, "Your assistant can add what an order cost."),
        Item(Kind.NEW, "A reminder when a package has been waiting at the pickup point for 3 days, and again after 7."),
        Item(Kind.NEW, "A reminder 5 days before AliExpress buyer protection ends for an order that has not arrived."),
        Item(Kind.NEW, "In Statistics, tap a month to see its orders with their store and price."),
        Item(Kind.NEW, "Settings can hide the button for adding a package by hand."),
        Item(Kind.NEW, "Packages show the icon of the store they came from, once an assistant is connected."),
        Item(Kind.NEW, "Combined packages open and close with a small arrow. Settings has a choice for how they start: closed or open."),
        Item(Kind.IMPROVEMENT, "Statistics show AliExpress and other stores separately, and Top stores lists real stores instead of AliExpress sellers."),
        Item(Kind.IMPROVEMENT, "With an assistant connected, the store's icon and name are on the line under the package name."),
        Item(Kind.IMPROVEMENT, "Setting up the assistant skips the sign-in page when you are already signed in."),
        Item(Kind.BUGFIX, "AliExpress order dates are read again. Orders already in the app get theirs with the next AliExpress sync."),
        Item(Kind.BUGFIX, "Spending this month is no longer always 0."),
        Item(Kind.BUGFIX, "The average delivery time uses only packages with a known order date."),
        Item(Kind.BUGFIX, "Combined packages line up with the other cards."),
        Item(Kind.BUGFIX, "The AliExpress sign-in shows the phone-sized page again."),
        Item(Kind.BUGFIX, "Packages you move to Received by hand now show as Delivered and stop updating.")
    )
}
