package com.ghostmesh.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * GhostMesh UI: dark cyber neo-brutalism, pure English, programmatic views.
 * Screens: Splash -> Permissions -> Home -> Lobby -> Chat.
 * FLAG_SECURE is always on: screenshots and screen recording are blocked.
 */
class MainActivity : Activity(), MeshManager.Listener {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var mesh: MeshManager

    private enum class Screen { SPLASH, PERMISSIONS, HOME, LOBBY, CHAT }
    private var screen = Screen.SPLASH

    private val messages = mutableListOf<ChatMessage>()
    private val foundPeers = LinkedHashMap<String, String>() // endpointId -> name
    private var codename: String = "Ghost-" + Random.nextInt(0x1000, 0xFFFF).toString(16).uppercase()

    // chat view refs
    private var messageBox: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private var chatHeader: TextView? = null
    private var lobbyStatus: TextView? = null
    private var foundBox: LinearLayout? = null
    private var connectedBox: LinearLayout? = null
    private var openChatView: View? = null
    private var overlay: View? = null
    private var micIcon: IconView? = null
    private var appInForeground = false
    private var unreadCount = 0

    private data class PendingRequest(val endpointId: String, val name: String, val token: String, val accept: (Boolean) -> Unit)
    private val pendingRequests = ArrayDeque<PendingRequest>()

    companion object {
        const val VERSION_LABEL = "- V1.2"
        const val PHOTO_DELETE_SECONDS = 60
        private const val REQ_PERMISSIONS = 41
        private const val REQ_PHOTO = 42

        val BG = Color.parseColor("#050807")
        val PANEL = Color.parseColor("#0B100E")
        val GREEN = Color.parseColor("#00FF88")
        val CYAN = Color.parseColor("#00E5FF")
        val MAGENTA = Color.parseColor("#FF2E88")
        val YELLOW = Color.parseColor("#FFE600")
        val WHITE = Color.parseColor("#FAFBF7")
        val DIM = Color.parseColor("#AFBAB4")
        val LINE = Color.parseColor("#29332F")
        val DARK_GREEN = Color.parseColor("#036B42")
        val GREY_SHADOW = Color.parseColor("#626964")
    }

    // ---------------- activity ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        GhostNotifications.ensureChannels(this)
        mesh = MeshManager(this, this)
        mesh.myName = codename
        root = FrameLayout(this).apply { setBackgroundColor(BG) }
        setContentView(root)
        showSplash()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        GhostNotifications.cancelAll(this)
        if (::mesh.isInitialized) mesh.endSession()
        wipeMessages()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        appInForeground = true
        if (screen == Screen.CHAT) {
            unreadCount = 0
            GhostNotifications.cancelMessages(this)
        }
    }

    override fun onPause() {
        appInForeground = false
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            overlay != null -> closeOverlay()
            screen == Screen.CHAT -> showLobby()
            screen == Screen.LOBBY -> endSessionToHome()
            else -> super.onBackPressed()
        }
    }

    // ---------------- style helpers ----------------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun brutalBg(fill: Int, stroke: Int, shadow: Int, strokeDp: Int = 2, offsetDp: Int = 5): LayerDrawable {
        val shadowRect = GradientDrawable().apply {
            setColor(shadow)
            cornerRadius = dp(5).toFloat()
        }
        val mainRect = GradientDrawable().apply {
            setColor(fill)
            setStroke(dp(strokeDp), stroke)
            cornerRadius = dp(5).toFloat()
        }
        return LayerDrawable(arrayOf(shadowRect, mainRect)).apply {
            setLayerInset(0, dp(offsetDp), dp(offsetDp), 0, 0)
            setLayerInset(1, 0, 0, dp(offsetDp), dp(offsetDp))
        }
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = true): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = when {
                size >= 24f -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
                size <= 13f -> if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
                bold -> Typeface.create("sans-serif", Typeface.BOLD)
                else -> Typeface.create("sans-serif", Typeface.NORMAL)
            }
            includeFontPadding = false
            if (size >= 20f) letterSpacing = 0.02f
        }

    private fun brutalButton(text: String, fill: Int, fg: Int, shadow: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(fg)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            isAllCaps = false
            background = brutalBg(fill, WHITE, shadow)
            setPadding(dp(16), dp(14), dp(16), dp(18))
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    private fun card(fill: Int = PANEL, stroke: Int = WHITE, shadow: Int = GREEN): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = brutalBg(fill, stroke, shadow)
            setPadding(dp(16), dp(16), dp(16), dp(20))
        }

    private fun column(paddingDp: Int = 20): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
    }

    private fun spacer(heightDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(heightDp))
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun wordmark(size: Float): TextView {
        val text = SpannableString("GhostMesh")
        text.setSpan(ForegroundColorSpan(WHITE), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSpan(ForegroundColorSpan(GREEN), 5, 9, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return label("", size, WHITE).apply { this.text = text }
    }

    private fun topBar(inset: Boolean = false): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(if (inset) dp(16) else 0, dp(10), if (inset) dp(16) else 0, dp(10))
            setBackgroundColor(BG)
        }
        bar.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo_lockup)
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(dp(150), dp(34))
        })
        bar.addView(label("  $VERSION_LABEL", 13f, DIM))
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = brutalBg(BG, GREEN, GREEN, 2, 3)
            setPadding(dp(8), dp(5), dp(11), dp(8))
        }
        val lockIcon = icon("lock", GREEN, 16)
        lockIcon.startPulse()
        pill.addView(lockIcon)
        pill.addView(spacerW(5))
        pill.addView(label("E2EE", 12f, GREEN))
        bar.addView(pill)
        return bar
    }

    private fun spacerW(widthDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(widthDp), 1)
    }


    /** Website intro grid pattern: 48px cells, #18241D lines on #050807. */
    private fun gridBackground(): BitmapDrawable {
        val cell = dp(48)
        val bitmap = Bitmap.createBitmap(cell, cell, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(BG)
        val paint = android.graphics.Paint().apply {
            color = Color.parseColor("#18241D")
            strokeWidth = 1f
        }
        canvas.drawLine(0f, 0f, 0f, cell.toFloat(), paint)
        canvas.drawLine(0f, 0f, cell.toFloat(), 0f, paint)
        return BitmapDrawable(resources, bitmap).apply {
            tileModeX = android.graphics.Shader.TileMode.REPEAT
            tileModeY = android.graphics.Shader.TileMode.REPEAT
        }
    }

    private fun setScreen(view: View, newScreen: Screen) {
        screen = newScreen
        overlay = null
        root.removeAllViews()
        root.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    // ---------------- splash ----------------

    private fun showSplash() {
        val col = column().apply {
            gravity = Gravity.CENTER
            background = gridBackground()
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.logo_mark)
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(dp(230), dp(175))
            alpha = 0f; scaleX = 0.75f; scaleY = 0.75f
        }
        val name = ImageView(this).apply {
            setImageResource(R.drawable.logo_lockup)
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(dp(300), dp(62))
            alpha = 0f
        }
        val tag = label("OFFLINE. ENCRYPTED. NO TRACE.", 13f, CYAN).apply {
            gravity = Gravity.CENTER; alpha = 0f
        }
        col.addView(logo)
        col.addView(spacer(18))
        col.addView(name)
        col.addView(spacer(10))
        col.addView(tag)
        setScreen(col, Screen.SPLASH)
        logo.animate().alpha(1f).scaleX(1.04f).scaleY(1.04f).setDuration(550)
            .withEndAction {
                logo.animate().scaleX(1f).scaleY(1f).setDuration(350).start()
            }.start()
        name.animate().alpha(1f).translationY(0f).setStartDelay(300).setDuration(450).start()
        name.translationY = dp(14).toFloat()
        tag.animate().alpha(1f).setStartDelay(600).setDuration(450).start()
        handler.postDelayed({
            if (screen == Screen.SPLASH) {
                if (missingPermissions().isEmpty()) showHome() else showPermissions()
            }
        }, 1700)
    }

    // ---------------- permissions ----------------

    private fun requiredPermissions(): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        if (Build.VERSION.SDK_INT >= 31) {
            list += Manifest.permission.BLUETOOTH_SCAN to "Find nearby ghosts over Bluetooth"
            list += Manifest.permission.BLUETOOTH_ADVERTISE to "Let nearby ghosts find you"
            list += Manifest.permission.BLUETOOTH_CONNECT to "Connect to nearby ghosts"
        } else {
            list += Manifest.permission.ACCESS_FINE_LOCATION to "Android requires this for Bluetooth scanning on older versions. GhostMesh never tracks you."
        }
        if (Build.VERSION.SDK_INT >= 33) {
            list += Manifest.permission.NEARBY_WIFI_DEVICES to "Fast offline transfer over Wi-Fi Direct (no internet)"
        }
        if (Build.VERSION.SDK_INT >= 33) {
            list += Manifest.permission.POST_NOTIFICATIONS to "Popup alerts for encrypted messages (content is never shown)"
        }
        list += Manifest.permission.RECORD_AUDIO to "Voice notes (only while you record)"
        return list
    }

    private fun missingPermissions(): List<String> =
        requiredPermissions().map { it.first }.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }

    private fun showPermissions() {
        val col = column()
        col.addView(topBar())
        col.addView(spacer(14))
        val accessHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        accessHead.addView(icon("shield", GREEN, 28))
        accessHead.addView(spacerW(10))
        accessHead.addView(label("ACCESS CHECK", 26f, WHITE))
        col.addView(accessHead)
        col.addView(spacer(8))
        col.addView(label(
            "GhostMesh works fully offline. It needs these permissions to find and connect to phones near you. Nothing leaves this device except encrypted messages to ghosts you accept.",
            14f, DIM, bold = false
        ).apply {
            setLineSpacing(0f, 1.35f)
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
        }, matchWrap())
        col.addView(spacer(18))
        for ((perm, why) in requiredPermissions()) {
            val granted = checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
            val row = card(PANEL, if (granted) GREEN else MAGENTA, if (granted) GREEN else MAGENTA)
            val headRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            headRow.addView(icon(if (granted) "check" else "alert", if (granted) GREEN else MAGENTA, 20))
            headRow.addView(spacerW(8))
            headRow.addView(label(perm.substringAfterLast('.'), 14f, if (granted) GREEN else MAGENTA))
            row.addView(headRow)
            row.addView(spacer(6))
            row.addView(label(why, 13f, DIM, bold = false))
            col.addView(row, matchWrap())
            col.addView(spacer(12))
        }
        col.addView(spacer(6))
        col.addView(iconTextButton("GRANT PERMISSIONS", "key", GREEN, Color.BLACK, DARK_GREEN) {
            requestPermissions(missingPermissions().toTypedArray(), REQ_PERMISSIONS)
        }, matchWrap())
        col.addView(spacer(12))
        col.addView(iconTextButton("CONTINUE WITHOUT MIC", "chevron", BG, CYAN, CYAN) {
            val missingCore = missingPermissions().filter { it != Manifest.permission.RECORD_AUDIO && (Build.VERSION.SDK_INT < 33 || it != Manifest.permission.POST_NOTIFICATIONS) }
            if (missingCore.isEmpty()) showHome()
            else toast("Bluetooth / Nearby permission is required for the mesh.")
        }, matchWrap())
        setScreen(ScrollView(this).apply { addView(col) }, Screen.PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS && screen == Screen.PERMISSIONS) {
            val missingCore = missingPermissions().filter { it != Manifest.permission.RECORD_AUDIO && (Build.VERSION.SDK_INT < 33 || it != Manifest.permission.POST_NOTIFICATIONS) }
            if (missingCore.isEmpty()) showHome() else showPermissions()
        }
    }

    // ---------------- home ----------------

    private fun showHome() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val col = column().apply { background = gridBackground() }
        col.addView(topBar())
        col.addView(spacer(16))
        val tagline = SpannableString("NO INTERNET. NO SERVERS. NO TRACE.")
        tagline.setSpan(ForegroundColorSpan(WHITE), 0, 12, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        tagline.setSpan(ForegroundColorSpan(CYAN), 13, 24, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        tagline.setSpan(ForegroundColorSpan(GREEN), 25, 34, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        col.addView(label("", 24f, WHITE).apply {
            text = tagline
            setSingleLine(true)
            maxLines = 1
            ellipsize = null
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setAutoSizeTextTypeUniformWithConfiguration(14, 24, 1, TypedValue.COMPLEX_UNIT_SP)
        }, matchWrap())
        col.addView(spacer(12))
        col.addView(label(
            "Chat with people physically near you over Bluetooth and Wi-Fi Direct. Every message is end-to-end encrypted and lives only in RAM.",
            14f, DIM, bold = false
        ).apply {
            setLineSpacing(0f, 1.35f)
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
        }, matchWrap())
        col.addView(spacer(16))
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun chip(iconName: String, text: String, color: Int): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = brutalBg(BG, color, color, 2, 3)
                setPadding(dp(4), dp(3), dp(6), dp(5))
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(32))
                addView(icon(iconName, color, 14))
                addView(spacerW(5))
                addView(label(text, 10f, color))
            }
        chips.addView(chip("wifi-off", "OFFLINE", CYAN))
        chips.addView(spacerW(8))
        chips.addView(chip("lock", "E2EE", GREEN))
        chips.addView(spacerW(8))
        chips.addView(chip("ghost", "RAM ONLY", MAGENTA))
        col.addView(chips, matchWrap())
        col.addView(spacer(20))

        val nameCard = card()
        nameCard.addView(label("YOUR CODENAME", 12f, CYAN))
        nameCard.addView(spacer(8))
        val nameInput = EditText(this).apply {
            setText(codename)
            textSize = 18f
            setTextColor(WHITE)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setHintTextColor(DIM)
            hint = "Ghost-0000"
            background = brutalBg(BG, DIM, DIM, 2, 3)
            setPadding(dp(12), dp(10), dp(14), dp(12))
            setSingleLine(true)
        }
        nameCard.addView(nameInput, matchWrap())
        nameCard.addView(spacer(8))
        nameCard.addView(label("Shown to nearby ghosts. Change it every session if you want.", 12f, DIM, bold = false))
        col.addView(nameCard, matchWrap())
        col.addView(spacer(18))

        fun applyName(): Boolean {
            val name = nameInput.text.toString().trim()
            if (name.isEmpty()) { toast("Enter a codename first."); return false }
            codename = name.take(24)
            mesh.myName = codename
            return true
        }

        col.addView(iconTextButton("CREATE MESH", "signal", GREEN, Color.BLACK, DARK_GREEN) {
            if (applyName()) { showLobby(); mesh.startHosting() }
        }, matchWrap())
        col.addView(spacer(14))
        col.addView(iconTextButton("JOIN MESH", "radar", Color.parseColor("#080D0B"), WHITE, GREY_SHADOW, CYAN) {
            if (applyName()) { showLobby(); mesh.startJoining() }
        }, matchWrap())
        col.addView(spacer(20))

        val info = card(PANEL, YELLOW, YELLOW)
        val infoHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        infoHead.addView(icon("terminal", YELLOW, 20))
        infoHead.addView(spacerW(8))
        infoHead.addView(label("HOW IT WORKS", 14f, YELLOW))
        infoHead.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        for (dotColor in listOf(MAGENTA, YELLOW, GREEN)) {
            infoHead.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dotColor) }
                layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { leftMargin = dp(6) }
            })
        }
        info.addView(infoHead)
        info.addView(spacer(6))
        info.addView(label("> ghostmesh --connect nearby", 11f, DIM))
        info.addView(spacer(14))
        data class Step(val num: String, val iconName: String, val color: Int, val title: String, val body: String)
        val steps = listOf(
            Step("01", "signal", GREEN, "CREATE OR JOIN", "One phone taps CREATE MESH. Everyone else taps JOIN MESH."),
            Step("02", "radar", CYAN, "STAY NEARBY", "Keep phones within roughly 10-50 metres. Bluetooth and Wi-Fi stay ON - internet is never used."),
            Step("03", "shield", MAGENTA, "VERIFY THE GHOST", "Accept only people you trust. Compare the auth code on both phones before chatting."),
            Step("04", "trash", YELLOW, "LEAVE NO TRACE", "Photos delete 60 seconds after viewing. End the session and the whole chat is wiped.")
        )
        for ((index, step) in steps.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = brutalBg(BG, step.color, step.color, 2, 3)
                setPadding(dp(12), dp(11), dp(14), dp(14))
            }
            val badge = FrameLayout(this).apply {
                background = brutalBg(step.color, step.color, step.color, 2, 2)
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            }
            badge.addView(label(step.num, 14f, Color.BLACK).apply {
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            })
            row.addView(badge)
            row.addView(spacerW(12))
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(icon(step.iconName, step.color, 16))
            titleRow.addView(spacerW(6))
            titleRow.addView(label(step.title, 12f, step.color))
            texts.addView(titleRow)
            texts.addView(spacer(4))
            texts.addView(label(step.body, 13f, WHITE, bold = false).apply { setLineSpacing(0f, 1.3f) })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            info.addView(row, matchWrap())
            if (index < steps.lastIndex) {
                val connector = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                connector.addView(View(this), LinearLayout.LayoutParams(dp(32), dp(12)))
                connector.addView(View(this).apply {
                    setBackgroundColor(step.color)
                    layoutParams = LinearLayout.LayoutParams(dp(3), dp(12))
                })
                info.addView(connector)
            }
        }
        info.addView(spacer(14))
        info.addView(label("[ OFFLINE ]  [ E2EE ]  [ RAM ONLY ]", 11f, GREEN).apply { gravity = Gravity.CENTER })
        col.addView(info, matchWrap())
        setScreen(ScrollView(this).apply { addView(col) }, Screen.HOME)
    }

    // ---------------- lobby ----------------

    private fun showLobby() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val col = column()
        col.addView(topBar())
        col.addView(spacer(14))
        col.addView(label(if (mesh.isHost) "MESH LIVE" else "FINDING GHOSTS", 26f, WHITE))
        col.addView(spacer(8))
        lobbyStatus = label("Starting...", 14f, CYAN, bold = false)
        col.addView(lobbyStatus)
        col.addView(spacer(18))

        val nearbyHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val radarIcon = icon("radar", MAGENTA, 20)
        radarIcon.startSpin()
        nearbyHead.addView(radarIcon)
        nearbyHead.addView(spacerW(8))
        nearbyHead.addView(label("NEARBY GHOSTS", 13f, MAGENTA))
        col.addView(nearbyHead)
        col.addView(spacer(8))
        foundBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(foundBox)
        col.addView(spacer(16))

        val connectedHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        connectedHead.addView(icon("users", GREEN, 20))
        connectedHead.addView(spacerW(8))
        connectedHead.addView(label("CONNECTED", 13f, GREEN))
        col.addView(connectedHead)
        col.addView(spacer(8))
        connectedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(connectedBox)
        col.addView(spacer(18))

        val openChatRow = iconTextButton("OPEN CHAT", "users", GREEN, Color.BLACK, DARK_GREEN) { showChat() }
        openChatRow.tag = "openChat"
        col.addView(openChatRow, matchWrap())
        openChatView = openChatRow
        col.addView(spacer(12))
        col.addView(iconTextButton("END SESSION + WIPE", "trash", BG, MAGENTA, MAGENTA) { endSessionToHome() }, matchWrap())
        setScreen(ScrollView(this).apply { addView(col) }, Screen.LOBBY)
        refreshLobby()
    }

    private fun refreshLobby() {
        if (screen != Screen.LOBBY) return
        val found = foundBox ?: return
        found.removeAllViews()
        val connectedIds = mesh.connectedPeers.map { it.endpointId }.toSet()
        val available = foundPeers.filterKeys { it !in connectedIds }
        if (available.isEmpty()) {
            found.addView(label("No ghosts found yet. Keep both phones unlocked and close.", 13f, DIM, bold = false))
        }
        for ((endpointId, name) in available) {
            found.addView(iconTextButton("CONNECT: $name", "ghost", BG, WHITE, CYAN) {
                mesh.connect(endpointId, name)
            }, matchWrap())
            found.addView(spacer(10))
        }
        val connected = connectedBox ?: return
        connected.removeAllViews()
        if (mesh.connectedPeers.isEmpty()) {
            connected.addView(label("Nobody connected yet.", 13f, DIM, bold = false))
        }
        for (peer in mesh.connectedPeers) {
            val row = card(PANEL, if (peer.secure) GREEN else YELLOW, if (peer.secure) GREEN else YELLOW)
            row.addView(label(peer.name, 16f, WHITE))
            row.addView(spacer(4))
            row.addView(label(
                if (peer.secure) "[ SECURE LINK - X25519 + AES-256-GCM ]" else "[ HANDSHAKING... ]",
                12f, if (peer.secure) GREEN else YELLOW
            ))
            connected.addView(row, matchWrap())
            connected.addView(spacer(10))
        }
        openChatView?.isEnabled = mesh.securePeerCount > 0
        openChatView?.alpha = if (mesh.securePeerCount > 0) 1f else 0.45f
    }

    // ---------------- chat ----------------

    private fun showChat() {
        unreadCount = 0
        GhostNotifications.cancelMessages(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        col.addView(topBar(inset = true))
        chatHeader = label("", 12f, CYAN).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        col.addView(chatHeader)
        col.addView(View(this).apply {
            setBackgroundColor(LINE)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2))
        })
        chatScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        messageBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        chatScroll!!.addView(messageBox)
        col.addView(chatScroll)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(14))
            setBackgroundColor(PANEL)
        }
        val input = EditText(this).apply {
            hint = "Type a secret..."
            setHintTextColor(DIM)
            setTextColor(WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            background = brutalBg(BG, WHITE, GREEN, 2, 3)
            setPadding(dp(12), dp(10), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        inputRow.addView(iconButton("image", CYAN, "Send photo") { pickPhoto() })
        inputRow.addView(spacerW(8))
        val micButton = iconButton("mic", MAGENTA, "Record voice note") { toggleVoice() }
        micIcon = micButton.tag as IconView
        inputRow.addView(micButton)
        inputRow.addView(spacerW(8))
        inputRow.addView(input)
        inputRow.addView(spacerW(8))
        inputRow.addView(iconButton("send", GREEN, "Send message") {
            val text = input.text.toString().trim()
            if (text.isNotEmpty()) {
                mesh.sendText(text)?.let { addMessage(it) }
                input.setText("")
            }
        })
        col.addView(inputRow)
        setScreen(col, Screen.CHAT)
        refreshChatHeader()
        rebuildMessages()
    }

    private fun smallButton(text: String, color: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(if (color == GREEN) Color.BLACK else color)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            isAllCaps = false
            background = brutalBg(if (color == GREEN) GREEN else BG, color, color, 2, 3)
            setPadding(dp(10), dp(10), dp(12), dp(12))
            stateListAnimator = null
            setOnClickListener { onClick() }
        }


    private fun icon(name: String, color: Int, sizeDp: Int = 22): IconView =
        IconView(this, name, color).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }

    private fun iconTextButton(
        text: String, iconName: String, fill: Int, fg: Int, shadow: Int,
        iconColor: Int = fg, onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = brutalBg(fill, if (fg == Color.BLACK) fill else WHITE, shadow, 2, 4)
            setPadding(dp(16), dp(13), dp(16), dp(17))
            minimumHeight = dp(56)
            isClickable = true
            isFocusable = true
        }
        val iv = icon(iconName, iconColor, 20)
        row.addView(iv)
        row.addView(spacerW(8))
        row.addView(label(text, 15f, fg).apply {
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = true
        })
        row.setOnClickListener { iv.bounce(); onClick() }
        return row
    }

    private fun iconButton(iconName: String, color: Int, desc: String, onClick: () -> Unit): FrameLayout {
        val frame = FrameLayout(this).apply {
            background = brutalBg(if (color == GREEN) GREEN else BG, color, color, 2, 3)
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
            isClickable = true
            isFocusable = true
            contentDescription = desc
        }
        val iv = IconView(this, iconName, if (color == GREEN) Color.BLACK else color).apply {
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
        }
        frame.addView(iv)
        frame.setOnClickListener { iv.bounce(); onClick() }
        frame.tag = iv
        return frame
    }

    private fun refreshChatHeader() {
        val names = mesh.connectedPeers.filter { it.secure }.joinToString(", ") { it.name }
        chatHeader?.text = if (names.isEmpty()) "[ NO SECURE LINK ]"
        else "[ E2EE ] $names  •  RAM ONLY  •  TAP END IN LOBBY TO WIPE"
    }

    private fun rebuildMessages() {
        val box = messageBox ?: return
        box.removeAllViews()
        if (messages.isEmpty()) {
            box.addView(label(
                "Secure channel open. Messages exist only on the phones in this mesh and vanish when the session ends.",
                13f, DIM, bold = false
            ).apply { gravity = Gravity.CENTER; setPadding(dp(10), dp(20), dp(10), dp(20)) })
        }
        for (message in messages) box.addView(messageView(message))
        scrollChatToBottom()
    }

    private fun retryMessage(message: ChatMessage) {
        message.deliveryStatus = "sending"
        message.deliveredCount = 0
        if (!mesh.resend(message)) {
            message.deliveryStatus = "failed"
            toast("No secure link yet. Connect to a ghost first.")
        }
        if (screen == Screen.CHAT) rebuildMessages()
    }

    private fun addMessage(message: ChatMessage) {
        messages.add(message)
        if (screen == Screen.CHAT) rebuildMessages()
    }

    private fun messageView(message: ChatMessage): View {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        if (message.kind == "system") {
            wrapper.gravity = Gravity.CENTER
            wrapper.addView(label(message.text, 12f, YELLOW).apply { gravity = Gravity.CENTER })
            return wrapper
        }
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = if (message.mine) brutalBg(GREEN, WHITE, MAGENTA)
            else brutalBg(PANEL, CYAN, CYAN)
            setPadding(dp(12), dp(10), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (message.mine) leftMargin = dp(48) else rightMargin = dp(48) }
        }
        val fg = if (message.mine) Color.BLACK else WHITE
        val sub = if (message.mine) Color.parseColor("#003B22") else DIM
        bubble.addView(label(if (message.mine) "YOU" else message.fromName.uppercase(), 11f, sub))
        bubble.addView(spacer(5))
        when {
            message.deleted -> bubble.addView(label("[ DELETED ]", 14f, sub))
            message.kind == "text" -> {
                bubble.addView(label(message.text, 15f, fg, bold = false)
                    .apply { setLineSpacing(0f, 1.3f) })
                if (message.mine) bubble.setOnClickListener {
                    if (message.deliveryStatus == "failed") retryMessage(message)
                }
            }
            message.kind == "photo" -> {
                val viewed = message.photoViewedAtMs > 0
                val photoRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                }
                photoRow.addView(icon("image", fg, 22))
                photoRow.addView(spacerW(8))
                photoRow.addView(label("PHOTO", 16f, fg))
                bubble.addView(photoRow)
                bubble.addView(spacer(4))
                bubble.addView(label(
                    if (viewed) "Deleting soon. Tap to view again." else "Tap to view. Deletes 60s after viewing.",
                    12f, sub, bold = false
                ))
                bubble.setOnClickListener {
                    if (message.mine && message.deliveryStatus == "failed") retryMessage(message)
                    else viewPhoto(message)
                }
            }
            message.kind == "voice" -> {
                val voiceRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                }
                voiceRow.addView(icon("play", fg, 20))
                voiceRow.addView(spacerW(6))
                voiceRow.addView(icon("wave", fg, 24))
                voiceRow.addView(spacerW(8))
                voiceRow.addView(label("VOICE ${message.durationSec}s", 15f, fg))
                bubble.addView(voiceRow)
                bubble.setOnClickListener {
                    if (message.mine && message.deliveryStatus == "failed") {
                        retryMessage(message)
                        return@setOnClickListener
                    }
                    val pcm = message.data ?: return@setOnClickListener
                    Voice.play(pcm) { }
                }
            }
        }
        if (message.mine) {
            bubble.addView(spacer(5))
            val statusText = when (message.deliveryStatus) {
                "delivered" -> "DELIVERED"
                "failed" -> "FAILED - TAP TO RETRY"
                "unconfirmed" -> "SENT - UNCONFIRMED, UPDATE OTHER PHONE"
                else -> if (message.targetCount > 1)
                    "SENDING ${message.deliveredCount}/${message.targetCount}..."
                else "SENDING..."
            }
            bubble.addView(label(statusText, 10f,
                if (message.deliveryStatus == "failed") MAGENTA else sub))
        }
        // Vertical LinearLayout defaults children to MATCH_PARENT width, which
        // would stretch the bubble full-width; force wrap so bubbles hug content.
        for (i in 0 until bubble.childCount) {
            val child = bubble.getChildAt(i)
            child.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        // Explicit bubble width from measured content (wrap_content alone
        // stretches in this hierarchy): hug short messages, cap long ones.
        val paint = android.graphics.Paint()
        fun textWidth(text: String, sizeSp: Float): Int {
            paint.textSize = sizeSp * resources.displayMetrics.scaledDensity
            return paint.measureText(text).toInt()
        }
        val contentWidth = when (message.kind) {
            "photo" -> maxOf(textWidth("Tap to view. Deletes 60s after viewing.", 12f), dp(120))
            "voice" -> dp(150)
            else -> maxOf(
                textWidth(message.text, 15f),
                textWidth(if (message.mine) "YOU" else message.fromName.uppercase(), 11f)
            )
        }
        bubble.layoutParams = LinearLayout.LayoutParams(
            minOf(dp(300), contentWidth + dp(34)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { if (message.mine) leftMargin = dp(48) else rightMargin = dp(48) }
        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        if (message.mine) {
            wrapper.addView(spacer)
            wrapper.addView(bubble)
        } else {
            wrapper.addView(bubble)
            wrapper.addView(spacer)
        }
        return wrapper
    }

    private fun scrollChatToBottom() {
        chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    // ---------------- photo ----------------

    private fun pickPhoto() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PHOTO)
        } catch (e: Exception) {
            toast("No gallery app found on this phone.")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PHOTO || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        try {
            val jpeg = compressPhoto(uri)
            if (jpeg == null) {
                toast("Could not read that photo.")
                return
            }
            mesh.sendPhoto(jpeg)?.let { addMessage(it) }
        } catch (e: Exception) {
            toast("Could not read that photo.")
        }
    }

    private fun compressPhoto(uri: Uri): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 1280) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        // Hard cap: an uncapped detailed 1280px JPEG can be several MB, which
        // is hundreds of mesh chunks and used to die silently in transfer.
        // Step quality, then dimensions, until it fits the wire budget.
        try {
            var quality = 80
            while (true) {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                val bytes = out.toByteArray()
                if (bytes.size <= Wire.MAX_PHOTO_BYTES) return bytes
                if (quality > 40) {
                    quality -= 15
                    continue
                }
                if (maxOf(bitmap.width, bitmap.height) <= 480) return bytes
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    maxOf(1, (bitmap.width * 0.75f).toInt()),
                    maxOf(1, (bitmap.height * 0.75f).toInt()),
                    true
                )
                if (scaled !== bitmap) bitmap.recycle()
                bitmap = scaled
                quality = 70
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun viewPhoto(message: ChatMessage) {
        val data = message.data ?: return
        if (message.photoViewedAtMs == 0L) {
            message.photoViewedAtMs = System.currentTimeMillis()
            schedulePhotoDelete(message)
        }
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return
        val col = column().apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E6000000"))
        }
        val countdown = label("", 15f, MAGENTA).apply { gravity = Gravity.CENTER }
        col.addView(countdown)
        col.addView(spacer(12))
        col.addView(ImageView(this).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            background = brutalBg(BG, WHITE, MAGENTA)
            setPadding(dp(4), dp(4), dp(8), dp(8))
        })
        col.addView(spacer(16))
        col.addView(iconTextButton("CLOSE", "x", BG, WHITE, WHITE) {
            bitmap.recycle()
            closeOverlay()
        }, matchWrap())
        showOverlay(col)

        val tick = object : Runnable {
            override fun run() {
                if (overlay == null) return
                val left = PHOTO_DELETE_SECONDS -
                    ((System.currentTimeMillis() - message.photoViewedAtMs) / 1000).toInt()
                if (left <= 0) {
                    bitmap.recycle()
                    closeOverlay()
                    return
                }
                countdown.text = "[ PHOTO SELF-DELETES IN ${left}s ]"
                handler.postDelayed(this, 500)
            }
        }
        tick.run()
    }

    private fun schedulePhotoDelete(message: ChatMessage) {
        handler.postDelayed({
            message.wipe()
            if (screen == Screen.CHAT) rebuildMessages()
        }, PHOTO_DELETE_SECONDS * 1000L)
    }

    // ---------------- voice ----------------

    private fun toggleVoice() {
        if (Voice.isRecording) {
            Voice.stopRecording()
            micIcon?.stopAnimation()
            toast("Voice note recorded. Sending...")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_PERMISSIONS)
            toast("Microphone permission needed for voice notes.")
            return
        }
        micIcon?.startBlink()
        toast("Recording... tap the mic again to send. Max ${Voice.MAX_SECONDS}s.")
        Voice.startRecording(
            onDone = { pcm, seconds ->
                runOnUiThread {
                    micIcon?.stopAnimation()
                    if (pcm.size < Voice.SAMPLE_RATE) toast("Voice note too short.")
                    else mesh.sendVoice(pcm, seconds)?.let { addMessage(it) }
                }
            },
            onError = { error -> runOnUiThread { toast(error) } }
        )
    }

    // ---------------- overlays ----------------

    private fun showOverlay(view: View) {
        closeOverlay()
        overlay = view
        root.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
    }

    private fun closeOverlay() {
        overlay?.let { root.removeView(it) }
        overlay = null
        showNextRequest()
    }

    private fun showNextRequest() {
        if (overlay != null || pendingRequests.isEmpty()) return
        val request = pendingRequests.removeFirst()
        val col = column().apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E6000000"))
        }
        val box = card(PANEL, MAGENTA, MAGENTA)
        box.addView(label("INCOMING GHOST", 13f, MAGENTA))
        box.addView(spacer(8))
        box.addView(label(request.name, 24f, WHITE))
        box.addView(spacer(12))
        box.addView(label("AUTH CODE - MUST MATCH BOTH PHONES", 12f, CYAN))
        box.addView(spacer(6))
        box.addView(label(request.token, 30f, GREEN).apply { gravity = Gravity.CENTER })
        box.addView(spacer(12))
        box.addView(label(
            "Accept only if this code matches the other phone and you know this person.",
            13f, DIM, bold = false
        ))
        box.addView(spacer(16))
        box.addView(iconTextButton("ACCEPT + ENCRYPT", "shield", GREEN, Color.BLACK, DARK_GREEN) {
            closeOverlay()
            request.accept(true)
        }, matchWrap())
        box.addView(spacer(12))
        box.addView(iconTextButton("REJECT", "x", BG, MAGENTA, MAGENTA) {
            closeOverlay()
            request.accept(false)
        }, matchWrap())
        col.addView(box, matchWrap())
        showOverlay(col)
    }

    // ---------------- session ----------------

    private fun endSessionToHome() {
        unreadCount = 0
        GhostNotifications.cancelAll(this)
        if (Voice.isRecording) Voice.stopRecording()
        mesh.endSession()
        wipeMessages()
        foundPeers.clear()
        pendingRequests.clear()
        closeOverlay()
        toast("Session ended. Chat and keys wiped.")
        showHome()
    }

    private fun wipeMessages() {
        messages.forEach { it.wipe() }
        messages.clear()
    }

    private fun toast(text: String) {
        runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    }

    private fun systemMessage(text: String) {
        addMessage(ChatMessage(Crypto.randomId(), "", "", false, "system", text))
    }

    // ---------------- MeshManager.Listener ----------------

    override fun onPeerFound(endpointId: String, name: String) = runOnUiThread {
        foundPeers[endpointId] = name
        refreshLobby()
    }

    override fun onPeerLost(endpointId: String) = runOnUiThread {
        foundPeers.remove(endpointId)
        refreshLobby()
    }

    override fun onConnectionRequest(endpointId: String, name: String, authToken: String, accept: (Boolean) -> Unit) {
        if (!appInForeground) GhostNotifications.notifyConnectionRequest(this)
        runOnUiThread {
            pendingRequests.addLast(PendingRequest(endpointId, name, authToken, accept))
            showNextRequest()
        }
    }

    override fun onPeerConnected(peer: MeshManager.Peer) = runOnUiThread {
        refreshLobby()
    }

    override fun onPeerSecure(peer: MeshManager.Peer) = runOnUiThread {
        refreshLobby()
        refreshChatHeader()
        if (screen == Screen.CHAT) systemMessage("[ SECURE LINK: ${peer.name} ]")
        else toast("Secure link with ${peer.name}.")
    }

    override fun onPeerDisconnected(peer: MeshManager.Peer) = runOnUiThread {
        refreshLobby()
        refreshChatHeader()
        if (screen == Screen.CHAT) systemMessage("[ ${peer.name} LEFT THE MESH ]")
    }

    override fun onMessage(message: ChatMessage) = runOnUiThread {
        addMessage(message)
        if (!appInForeground || screen != Screen.CHAT) {
            unreadCount++
            // Privacy: kind + count only, never content or sender name.
            GhostNotifications.notifyMessage(this, message.kind, unreadCount)
        }
    }

    override fun onDeliveryStatus(messageId: String, status: String, delivered: Int, total: Int) =
        runOnUiThread {
            val message = messages.firstOrNull { it.id == messageId } ?: return@runOnUiThread
            message.deliveryStatus = status
            message.deliveredCount = delivered
            if (total > 0) message.targetCount = total
            if (screen == Screen.CHAT) rebuildMessages()
            if (status == "failed") toast("Not delivered. Tap the message to retry.")
        }

    override fun onStatus(text: String) = runOnUiThread {
        if (screen == Screen.LOBBY) lobbyStatus?.text = text
    }

    override fun onError(text: String) = runOnUiThread {
        if (screen == Screen.LOBBY) lobbyStatus?.text = text
        toast(text)
    }
}
