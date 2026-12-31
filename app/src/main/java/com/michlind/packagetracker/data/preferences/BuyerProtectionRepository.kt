package com.michlind.packagetracker.data.preferences

import android.content.Context
import androidx.core.content.edit
import com.michlind.packagetracker.domain.BuyerProtection
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Until when AliExpress refunds each order that has not arrived, by order number. */
@Singleton
class BuyerProtectionRepository @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences("ptracker_settings", Context.MODE_PRIVATE)

    @Synchronized
    fun load(): Map<String, BuyerProtection.Ends> =
        prefs.getStringSet(KEY, null).orEmpty().mapNotNull { line ->
            val parts = line.split(':')
            val at = parts.getOrNull(1)?.toLongOrNull()
            if (parts.size != 3 || at == null) null else parts[0] to BuyerProtection.Ends(at, parts[2] == "1")
        }.toMap()

    /** Reads, changes and saves in one step: the import and the hourly run both write here. */
    @Synchronized
    fun <T> update(change: (Map<String, BuyerProtection.Ends>) -> Pair<Map<String, BuyerProtection.Ends>, T>): T {
        val (known, result) = change(load())
        prefs.edit { putStringSet(KEY, known.map { (id, e) -> "$id:${e.atMs}:${if (e.reminded) 1 else 0}" }.toSet()) }
        return result
    }

    private companion object {
        const val KEY = "buyer_protection"
    }
}
