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
 * Whether the main screen offers adding a package by hand (the + button). On
 * by default. Editing a package that is already there does not depend on it.
 */
@Singleton
class ManualAddPreferenceRepository @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _shown = MutableStateFlow(prefs.getBoolean(KEY_SHOWN, true))
    val shown: StateFlow<Boolean> = _shown.asStateFlow()

    fun setShown(value: Boolean) {
        prefs.edit { putBoolean(KEY_SHOWN, value) }
        _shown.value = value
    }

    private companion object {
        const val PREFS_NAME = "ptracker_settings"
        const val KEY_SHOWN = "manual_add_shown"
    }
}
