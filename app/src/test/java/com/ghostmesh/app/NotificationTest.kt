package com.ghostmesh.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationTest {

    @Test
    fun bodyNeverContainsContentOrSender() {
        assertEquals("New encrypted message", GhostNotifications.bodyFor("text", 1))
        assertEquals("Encrypted photo received", GhostNotifications.bodyFor("photo", 1))
        assertEquals("Encrypted voice note received", GhostNotifications.bodyFor("voice", 1))
        assertEquals("3 new encrypted messages", GhostNotifications.bodyFor("text", 3))
    }

    @Test
    fun messageNotificationPostsWithCustomLogoLayoutAndSecretVisibility() {
        val context = RuntimeEnvironment.getApplication()
        GhostNotifications.notifyMessage(context, "photo", 2)
        val manager = context.getSystemService(NotificationManager::class.java)
        val shadow = Shadows.shadowOf(manager)
        val posted = shadow.getNotification(GhostNotifications.ID_MESSAGE)
        assertNotNull("notification should be posted", posted)
        assertEquals(Notification.VISIBILITY_SECRET, posted.visibility)
        assertEquals("GhostMesh", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        val text = posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals("2 new encrypted messages", text)
        assertFalse(text.contains("secret", ignoreCase = true) && text.length > 40)
        // Custom creative layout with logo is attached
        assertNotNull(posted.contentView)
        assertNotNull(posted.bigContentView)
        // OPEN CHAT + DISMISS actions
        assertEquals(2, posted.actions.size)
        assertEquals("OPEN CHAT", posted.actions[0].title.toString())
        assertEquals("DISMISS", posted.actions[1].title.toString())
        // High-importance channel for heads-up popup
        val channel = manager.getNotificationChannel(GhostNotifications.CHANNEL_MESSAGES)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertTrue(channel.shouldVibrate())
    }

    @Test
    fun dismissReceiverCancelsNotification() {
        val context = RuntimeEnvironment.getApplication()
        GhostNotifications.notifyMessage(context, "text", 1)
        val manager = context.getSystemService(NotificationManager::class.java)
        val shadow = Shadows.shadowOf(manager)
        assertNotNull(shadow.getNotification(GhostNotifications.ID_MESSAGE))
        val intent = Intent(GhostNotifications.ACTION_DISMISS)
            .putExtra(GhostNotifications.EXTRA_ID, GhostNotifications.ID_MESSAGE)
        NotificationDismissReceiver().onReceive(context, intent)
        assertEquals(null, shadow.getNotification(GhostNotifications.ID_MESSAGE))
    }

    @Test
    fun connectionRequestNotificationHasNoSenderName() {
        val context = RuntimeEnvironment.getApplication()
        GhostNotifications.notifyConnectionRequest(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val posted = Shadows.shadowOf(manager).getNotification(GhostNotifications.ID_REQUEST)
        assertNotNull(posted)
        assertEquals(
            "A nearby ghost wants to connect",
            posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        )
        GhostNotifications.cancelAll(context)
    }
}
