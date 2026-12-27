package com.michlind.packagetracker.data.cloudsync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.michlind.packagetracker.util.NotificationUtils
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * The "Undo" action on the notification posted when the user's assistant
 * changed something through Cloud sync. Puts things back the way they were.
 */
@AndroidEntryPoint
class CloudSyncUndoReceiver : BroadcastReceiver() {

    @Inject
    lateinit var assistant: AssistantCommandProcessor

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_UNDO) return
        val activityId = intent.getLongExtra(EXTRA_ACTIVITY_ID, -1L)
        if (activityId < 0L) return

        NotificationUtils.cancelAssistantChangeNotification(context, activityId)

        // The local restore is immediate; reporting it to the cloud may take
        // a moment, so hold the broadcast open, but not past its time limit.
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(UNDO_TIMEOUT_MS) { assistant.undo(activityId) }
            } catch (e: Exception) {
                Log.w(TAG, "undo failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "CloudSyncUndo"
        private const val UNDO_TIMEOUT_MS = 8_000L

        const val ACTION_UNDO = "com.michlind.packagetracker.cloudsync.UNDO"
        const val EXTRA_ACTIVITY_ID = "activity_id"
    }
}
