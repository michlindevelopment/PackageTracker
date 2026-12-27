package com.michlind.packagetracker.ui.home

/**
 * Which combined-package cards show their items. [openByDefault] is the
 * setting; [flipped] holds the cards the user opened or closed by hand
 * (by tracking number), so that survives scrolling and a refresh. Changing
 * the setting makes every card follow it again.
 */
data class CombinedCards(
    val openByDefault: Boolean = false,
    val flipped: Set<String> = emptySet()
) {
    fun isOpen(trackingNumber: String): Boolean = openByDefault != (trackingNumber in flipped)

    fun toggled(trackingNumber: String): CombinedCards =
        copy(flipped = if (trackingNumber in flipped) flipped - trackingNumber else flipped + trackingNumber)

    fun withDefault(open: Boolean): CombinedCards =
        if (open == openByDefault) this else CombinedCards(openByDefault = open)
}
