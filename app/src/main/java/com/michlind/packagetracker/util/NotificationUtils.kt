package com.michlind.packagetracker.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.michlind.packagetracker.MainActivity
import com.michlind.packagetracker.R
import com.michlind.packagetracker.data.cloudsync.CloudSyncUndoReceiver

object NotificationUtils {

    private const val TAG = "NotifUtils"

    const val CHANNEL_ID = "package_updates"
    private const val CHANNEL_NAME = "Package Updates"
    private const val CHANNEL_DESCRIPTION = "Notifications when your package status changes"

    fun createNotificationChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = CHANNEL_DESCRIPTION
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
        Log.d(TAG, "channel '$CHANNEL_ID' created/updated")
    }

    fun sendStatusUpdateNotification(
        context: Context,
        packageId: Long,
        packageName: String,
        newStatus: String,
        photoUri: String? = null
    ) {
        Log.d(TAG, "sendStatusUpdateNotification id=$packageId name=\"$packageName\" status=\"$newStatus\" photoUri=\"${photoUri ?: "<none>"}\"")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            Log.d(TAG, "POST_NOTIFICATIONS permission granted=$granted")
            if (!granted) {
                Log.w(TAG, "permission missing — silently dropping notification id=$packageId")
                return
            }
        }

        val nmc = NotificationManagerCompat.from(context)
        val areEnabled = nmc.areNotificationsEnabled()
        Log.d(TAG, "areNotificationsEnabled=$areEnabled")

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("package_id", packageId)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            packageId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val largeIcon = loadBitmap(context, photoUri)
        Log.d(TAG, "largeIcon loaded=${largeIcon != null}")

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_empty_transit)
            .setContentTitle(packageName)
            .setContentText(newStatus)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        if (largeIcon != null) {
            builder
                .setLargeIcon(largeIcon)
                // Expanded layout shows the photo big with the standard text below.
                .setStyle(
                    NotificationCompat.BigPictureStyle()
                        .bigPicture(largeIcon)
                        .bigLargeIcon(null as Bitmap?)
                )
        }
        val notification = builder.build()

        try {
            nmc.notify(packageId.toInt(), notification)
            Log.d(TAG, "notify() called for id=$packageId (channel=$CHANNEL_ID)")
        } catch (se: SecurityException) {
            Log.e(TAG, "SecurityException posting notification id=$packageId", se)
        } catch (e: Exception) {
            Log.e(TAG, "Exception posting notification id=$packageId", e)
        }
    }

    const val EXTRA_OPEN_ASSISTANT = "open_assistant"

    /** Notification id used for the change recorded as assistant activity [activityId]. */
    fun assistantActivityNotificationId(activityId: Long): Int = "assistant-activity:$activityId".hashCode()

    private val assistantSummaryNotificationId = "assistant-summary".hashCode()

    private fun mayNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Tells the user about one thing the assistant did through Cloud sync,
     * with an Undo action (see CloudSyncUndoReceiver). Posted whether or not
     * status-update notifications are on: a change made from outside should
     * never be silent. Tapping it opens [packageId], or the Personal
     * Assistant page when there is none.
     */
    fun sendAssistantChangeNotification(
        context: Context,
        activityId: Long,
        packageId: Long?,
        title: String,
        text: String
    ) {
        if (!mayNotify(context)) {
            Log.w(TAG, "permission missing — dropping assistant change notification")
            return
        }
        val notificationId = assistantActivityNotificationId(activityId)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (packageId != null) putExtra("package_id", packageId) else putExtra(EXTRA_OPEN_ASSISTANT, true)
        }
        val openPending = PendingIntent.getActivity(
            context,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val undoIntent = Intent(context, CloudSyncUndoReceiver::class.java).apply {
            action = CloudSyncUndoReceiver.ACTION_UNDO
            putExtra(CloudSyncUndoReceiver.EXTRA_ACTIVITY_ID, activityId)
        }
        val undoPending = PendingIntent.getBroadcast(
            context,
            notificationId,
            undoIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_empty_transit)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openPending)
            .setAutoCancel(true)
            .addAction(0, "Undo", undoPending)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (e: Exception) {
            Log.e(TAG, "Exception posting assistant change notification", e)
        }
    }

    /**
     * One notification for several things the assistant did, or for requests
     * that wait for approval. Opens the Personal Assistant page, where each
     * entry has its own Undo or Approve.
     */
    fun sendAssistantSummaryNotification(context: Context, title: String, text: String) {
        if (!mayNotify(context)) {
            Log.w(TAG, "permission missing — dropping assistant summary notification")
            return
        }
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_ASSISTANT, true)
        }
        val openPending = PendingIntent.getActivity(
            context,
            assistantSummaryNotificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_empty_transit)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openPending)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(assistantSummaryNotificationId, notification)
        } catch (e: Exception) {
            Log.e(TAG, "Exception posting assistant summary notification", e)
        }
    }

    fun cancelAssistantChangeNotification(context: Context, activityId: Long) {
        NotificationManagerCompat.from(context).cancel(assistantActivityNotificationId(activityId))
    }

    // Decode a stored package image (file:// URI from RemoteImageDownloader,
    // a content:// URI, or a bare path) into a Bitmap suitable for
    // setLargeIcon / BigPictureStyle. Returns null if anything fails.
    private fun loadBitmap(context: Context, photoUri: String?): Bitmap? {
        if (photoUri.isNullOrBlank()) return null
        return runCatching {
            if (photoUri.startsWith("/")) {
                BitmapFactory.decodeFile(photoUri)
            } else {
                val uri = photoUri.toUri()
                if (uri.scheme == "file") {
                    BitmapFactory.decodeFile(uri.path)
                } else {
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it)
                    }
                }
            }
        }.onFailure { Log.w(TAG, "loadBitmap failed for \"$photoUri\"", it) }.getOrNull()
    }
}
