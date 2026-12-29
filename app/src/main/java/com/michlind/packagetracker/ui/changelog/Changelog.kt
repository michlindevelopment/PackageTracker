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
        Item(Kind.NEW, "Packages show the icon of the store they came from, once an assistant is connected. Already connected? Copy the prompt from Personal Assistant and paste it to your AI again. Your key stays the same."),
        Item(Kind.BUGFIX, "The AliExpress sign-in shows the phone-sized page again."),
        Item(Kind.NEW, "Combined packages open and close with a small arrow. Settings has a choice for how they start: closed or open."),
        Item(Kind.BUGFIX, "Packages you move to Received by hand now show as Delivered and stop updating.")
    )
}
