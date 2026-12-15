package com.ghostmesh.app

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ScreenshotTest {

    private fun capture(activity: MainActivity, name: String) {
        val decor = activity.window.decorView
        val width = 1080
        val height = 2340
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        val dir = File("../qa").apply { mkdirs() }
        val out = File(dir, name)
        FileOutputStream(out).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Screenshot written: qa/$name (${out.length()} bytes)")
        assertTrue(out.length() > 5000)
    }

    private fun allViews(view: View): List<View> {
        val out = mutableListOf(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) out += allViews(view.getChildAt(i))
        }
        return out
    }

    private fun texts(activity: MainActivity): String =
        allViews(activity.window.decorView)
            .filterIsInstance<TextView>()
            .joinToString("\n") { it.text.toString() }

    private fun callPrivate(activity: MainActivity, method: String, vararg args: Any?) {
        val types = args.map { it!!.javaClass }.toTypedArray()
        val m = MainActivity::class.java.getDeclaredMethod(method, *types)
        m.isAccessible = true
        m.invoke(activity, *args)
    }

    @Test
    fun fullFlowScreenshotsPhotoExpiryAndWipe() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val shadowApp = Shadows.shadowOf(activity.application)
        val looper = Shadows.shadowOf(Looper.getMainLooper())

        // Splash -> permissions onboarding (nothing granted yet)
        looper.idleFor(2, TimeUnit.SECONDS)
        assertTrue(texts(activity).contains("ACCESS CHECK"))
        capture(activity, "permissions.png")

        // Grant everything -> home
        shadowApp.grantPermissions(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.NEARBY_WIFI_DEVICES,
            Manifest.permission.RECORD_AUDIO
        )
        callPrivate(activity, "showHome")
        assertTrue(texts(activity).contains("CREATE MESH"))
        assertTrue(texts(activity).contains("JOIN MESH"))
        // Header version must be the installed versionName, never a stale hardcode.
        val installed = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
        assertEquals(installed, AppVersion.name(activity))
        assertTrue("header must show - V$installed, texts were:\n${texts(activity)}",
            texts(activity).contains("- V$installed"))
        assertTrue("stale hardcoded V1.2 label is back", !texts(activity).contains("V1.2"))
        capture(activity, "home.png")
        capture(activity, "home-v16.png")

        // Lobby (Nearby client is unavailable under Robolectric: must degrade, not crash)
        callPrivate(activity, "showLobby")
        assertTrue(texts(activity).contains("NEARBY GHOSTS"))
        capture(activity, "lobby.png")

        // Chat with injected messages: text, photo, voice, system
        callPrivate(activity, "showChat")
        val jpeg = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply {
                eraseColor(android.graphics.Color.parseColor("#00FF88"))
                compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
        }.toByteArray()
        val photo = ChatMessage("p1", "peer1", "Ghost-7F3A", false, "photo", "", jpeg, 0)
        callPrivate(activity, "addMessage", ChatMessage("s1", "", "", false, "system", "[ SECURE LINK: Ghost-7F3A ]"))
        callPrivate(activity, "addMessage", ChatMessage("t1", "peer1", "Ghost-7F3A", false, "text", "No internet. Still here."))
        callPrivate(activity, "addMessage", ChatMessage("t2", "me", "Ghost-0001", true, "text", "Encrypted and offline. Perfect."))
        callPrivate(activity, "addMessage", photo)
        callPrivate(activity, "addMessage", ChatMessage("v1", "peer1", "Ghost-7F3A", false, "voice", "", ByteArray(32000), 2))
        assertTrue(texts(activity).contains("PHOTO"))
        assertTrue(texts(activity).contains("VOICE 2s"))
        assertTrue(texts(activity).contains("- V$installed"))
        capture(activity, "chat.png")
        capture(activity, "chat-v16.png")
        allViews(activity.window.decorView).forEach { v ->
            val t = (v as? TextView)?.text?.toString() ?: ""
            if (t.contains("No internet") || t == "YOU" || t.contains("Encrypted"))
                println("VIEWDBG $t w=${v.width} parentW=${(v.parent as? View)?.width} lp=${v.layoutParams?.width}")
        }

        // Photo view -> 60s self-delete
        callPrivate(activity, "viewPhoto", photo)
        assertTrue(texts(activity).contains("SELF-DELETES"))
        capture(activity, "photo-viewer.png")
        looper.idleFor(61, TimeUnit.SECONDS)
        assertTrue("photo must be wiped after 60s", photo.deleted)
        assertEquals(null, photo.data)
        assertTrue(jpeg.all { it == 0.toByte() })

        // End session -> everything wiped, back home
        callPrivate(activity, "endSessionToHome")
        val messagesField = MainActivity::class.java.getDeclaredField("messages")
        messagesField.isAccessible = true
        assertEquals(0, (messagesField.get(activity) as List<*>).size)
        assertTrue(texts(activity).contains("CREATE MESH"))

        controller.pause().stop().destroy()
    }
}
