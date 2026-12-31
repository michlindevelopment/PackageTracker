package com.michlind.packagetracker.data.preferences

import android.content.Context
import androidx.core.content.edit
import com.michlind.packagetracker.domain.PickupReminder
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Since when each package waits at the pickup point, and which reminders were sent. */
@Singleton
class PickupReminderRepository @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences("ptracker_settings", Context.MODE_PRIVATE)

    fun load(): Map<Long, PickupReminder.Waiting> =
        prefs.getStringSet(KEY, null).orEmpty().mapNotNull { line ->
            val parts = line.split(':').map { it.toLongOrNull() ?: return@mapNotNull null }
            if (parts.size != 3) null else parts[0] to PickupReminder.Waiting(parts[1], parts[2].toInt())
        }.toMap()

    fun save(waiting: Map<Long, PickupReminder.Waiting>) = prefs.edit {
        putStringSet(KEY, waiting.map { (id, w) -> "$id:${w.sinceMs}:${w.reminded}" }.toSet())
    }

    private companion object {
        const val KEY = "pickup_reminders"
    }
}
