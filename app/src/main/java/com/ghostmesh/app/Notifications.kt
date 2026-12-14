package com.ghostmesh.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.widget.RemoteViews

/**
 * Creative GhostMesh notification popups with the supplied logo.
 * Privacy rule: notification text NEVER contains message content or sender name.
 * Only the kind (text/photo/voice) and an unread count are shown.
 * Lock-screen visibility is SECRET, so nothing shows on a locked phone.
 */
object GhostNotifications {

    const val CHANNEL_MESSAGES = "ghostmesh_messages"
    const val CHANNEL_REQUESTS = "ghostmesh_requests"
    const val ID_MESSAGE = 7001
    const val ID_REQUEST = 7002
    const val ACTION_DISMISS = "com.ghostmesh.app.action.DISMISS_NOTIFICATION"
    const val EXTRA_ID = "notification_id"

    /** Privacy-safe body text. Pure function so it is unit-testable. */
    fun bodyFor(kind: String, unreadCount: Int): String = when {
        unreadCount > 1 -> "$unreadCount new encrypted messages"
        kind == "photo" -> "Encrypted photo received"
        kind == "voice" -> "Encrypted voice note received"
        else -> "New encrypted message"
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val messages = NotificationChannel(
            CHANNEL_MESSAGES, "Encrypted messages", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Popup when an encrypted GhostMesh message arrives. Content is never shown."
            enableLights(true)
            lightColor = Color.parseColor("#00FF88")
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 90, 60, 90)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        val requests = NotificationChannel(
            CHANNEL_REQUESTS, "Connection requests", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Popup when a nearby ghost wants to connect."
            enableLights(true)
            lightColor = Color.parseColor("#00E5FF")
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(messages)
        manager.createNotificationChannel(requests)
    }

    private fun openIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun dismissIntent(context: Context, id: Int): PendingIntent {
        val intent = Intent(context, NotificationDismissReceiver::class.java).apply {
            action = ACTION_DISMISS
            putExtra(EXTRA_ID, id)
        }
        return PendingIntent.getBroadcast(
            context, id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun customViews(context: Context, body: String, id: Int): Pair<RemoteViews, RemoteViews> {
        val small = RemoteViews(context.packageName, R.layout.notification_ghost).apply {
            setTextViewText(R.id.notif_body, body)
        }
        val big = RemoteViews(context.packageName, R.layout.notification_ghost_big).apply {
            setTextViewText(R.id.notif_body, body)
            setOnClickPendingIntent(R.id.notif_open, openIntent(context, id + 10))
            setOnClickPendingIntent(R.id.notif_dismiss, dismissIntent(context, id))
        }
        return small to big
    }

    private fun baseBuilder(context: Context, channel: String, body: String, id: Int): Notification.Builder {
        val (small, big) = customViews(context, body, id)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, channel)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(context)
        }
        val largeIcon = try {
            BitmapFactory.decodeResource(context.resources, R.drawable.logo_mark)
        } catch (e: Exception) {
            null
        }
        if (largeIcon != null) builder.setLargeIcon(largeIcon)
        return builder
            .setSmallIcon(R.drawable.ic_stat_ghost)
            .setContentTitle("GhostMesh")
            .setContentText(body)
            .setSubText("E2EE · Content hidden")
            .setCustomContentView(small)
            .setCustomBigContentView(big)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setContentIntent(openIntent(context, id))
            .setDeleteIntent(dismissIntent(context, id))
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setColor(Color.parseColor("#00FF88"))
            .setShowWhen(true)
            .addAction(
                Notification.Action.Builder(null, "OPEN CHAT", openIntent(context, id + 20)).build()
            )
            .addAction(
                Notification.Action.Builder(null, "DISMISS", dismissIntent(context, id)).build()
            )
            .apply {
                if (Build.VERSION.SDK_INT < 26) {
                    @Suppress("DEPRECATION")
                    setPriority(Notification.PRIORITY_HIGH)
                    setDefaults(Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE)
                }
            }
    }

    fun notifyMessage(context: Context, kind: String, unreadCount: Int) {
        ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val body = bodyFor(kind, unreadCount)
        val notification = baseBuilder(context, CHANNEL_MESSAGES, body, ID_MESSAGE)
            .setNumber(unreadCount)
            .build()
        manager.notify(ID_MESSAGE, notification)
    }

    fun notifyConnectionRequest(context: Context) {
        ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val body = "A nearby ghost wants to connect"
        val notification = baseBuilder(context, CHANNEL_REQUESTS, body, ID_REQUEST)
            .setCategory(Notification.CATEGORY_CALL)
            .build()
        manager.notify(ID_REQUEST, notification)
    }

    fun cancelAll(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(ID_MESSAGE)
        manager.cancel(ID_REQUEST)
    }

    fun cancelMessages(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(ID_MESSAGE)
    }
}

/** Handles the DISMISS action inside the custom notification layout. */
class NotificationDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val id = intent?.getIntExtra(GhostNotifications.EXTRA_ID, GhostNotifications.ID_MESSAGE)
            ?: GhostNotifications.ID_MESSAGE
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(id)
    }
}
