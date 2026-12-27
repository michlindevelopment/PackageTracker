package com.michlind.packagetracker.data.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How combined-package cards start in the list: closed (only the header,
 * the default, also for people who had the app before this setting) or open
 * (with their items). The chevron on a card still opens or closes that one.
 */
@Singleton
class CombinedCardsPreferenceRepository @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _openByDefault = MutableStateFlow(prefs.getBoolean(KEY_OPEN, false))
    val openByDefault: StateFlow<Boolean> = _openByDefault.asStateFlow()

    fun setOpenByDefault(value: Boolean) {
        prefs.edit { putBoolean(KEY_OPEN, value) }
        _openByDefault.value = value
    }

    private companion object {
        const val PREFS_NAME = "ptracker_settings"
        const val KEY_OPEN = "combined_cards_open"
    }
}
