package app.sajiloshare

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.halostudio.capture.mirror.MirrorSender
import app.halostudio.capture.mirror.PairCode
import app.halostudio.capture.mirror.SendLevel
import app.halostudio.capture.mirror.UsbCable
import app.sajiloshare.Look.FILL
import app.sajiloshare.Look.WRAP
import app.sajiloshare.Look.box
import app.sajiloshare.Look.column
import app.sajiloshare.Look.dp
import app.sajiloshare.Look.label
import app.sajiloshare.Look.row
import app.sajiloshare.Look.size
import app.sajiloshare.Look.tappable

/** The whole app: one big button that shares this phone's screen with Sajilo Live on the streaming phone. */
class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("share", Context.MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var finder: Finder

    /** The phone the big button shares to: the last one, or one chosen since. */
    private var target: Target? = null
    private var level: SendLevel? = null   // null = automatic
    private var sound = true
    private var note = ""
    private var asked: Target? = null

    private lateinit var root: FrameLayout
    private lateinit var big: BigButton
    private lateinit var title: TextView
    private lateinit var status: TextView
    private lateinit var hint: TextView
    private lateinit var home: LinearLayout
    private lateinit var live: LinearLayout
    private lateinit var quality: TextView
    private lateinit var soundPill: TextView
    private lateinit var rows: List<TextView>
    private lateinit var tip: TextView
    private var scanner: View? = null
    private var camera: Scanner? = null
    private var sheet: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs.getString("host", null)?.let { target = Target(prefs.getString("name", "").orEmpty(), it, prefs.getInt("port", 47_800)) }
        level = SendLevel.entries.firstOrNull { it.name == prefs.getString("level", null) }
        sound = prefs.getBoolean("sound", true)
        finder = Finder(this) {
            // nothing chosen yet: the phone that is there is the right one
            if (target == null) finder.found.firstOrNull()?.let { target = it }
            show()
        }
        build()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), ASK_NOTE)
    }

    override fun onStart() { super.onStart(); finder.start(); main.post(tick) }
    override fun onStop() { finder.stop(); main.removeCallbacks(tick); closeScanner(); super.onStop() }
    override fun onDestroy() { sheet?.dismiss(); super.onDestroy() }

    private val tick = object : Runnable { override fun run() { show(); main.postDelayed(this, 500) } }

    // ------------------------------------------------------------------ sharing

    /** Where the phone is now: its address can change every time it joins the Wi-Fi. */
    private fun now(t: Target) = finder.found.firstOrNull { it.name == t.name } ?: t

    private fun begin(t: Target) {
        note = ""; asked = now(t)
        if (sound && Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), ASK_SOUND)
        else askScreen()
    }

    @Suppress("DEPRECATION")
    private fun askScreen() {
        val m = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        // the whole screen, without the "one app or everything" question
        startActivityForResult(if (Build.VERSION.SDK_INT >= 34) m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else m.createScreenCaptureIntent(), ASK_SCREEN)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val t = asked
        if (requestCode != ASK_SCREEN || t == null) return
        asked = null
        if (resultCode != RESULT_OK || data == null) { note = "Sharing was not allowed. Tap Start sharing to try again."; return show() }
        if (t.host != MirrorSender.CABLE) remember(t)
        ShareService.start(this, resultCode, data, t, level ?: automatic(), sound)
        show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        val ok = results.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            ASK_SOUND -> if (asked != null) askScreen()   // without it the picture still works
            ASK_CAMERA -> if (ok) openScanner() else { note = "Allow the camera to scan the code, or tap Wi-Fi."; show() }
        }
    }

    private fun remember(t: Target) {
        target = t
        prefs.edit().putString("name", t.name).putString("host", t.host).putInt("port", t.port).apply()
    }

    private fun automatic(): SendLevel {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val m = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return SendLevel.forPhone(m.totalMem / 1_073_741_824f, am.isLowRamDevice)
    }

    private fun cable() = UsbCable.studio(this)

    private fun tapBig() {
        val c = cable()
        val t = target
        when {
            c != null -> shareByCable()
            t != null -> begin(t)
            else -> scan()
        }
    }

    private fun shareByCable() {
        val c = cable() ?: return
        if (UsbCable.allowed(this, c)) begin(Target("Streaming phone (USB cable)", MirrorSender.CABLE, 0))
        else { UsbCable.askFor(this, c); note = "Allow the USB connection, then tap Start sharing again."; show() }
    }

    // ------------------------------------------------------------------ screen

    private fun build() {
        big = BigButton(this).apply { setOnClickListener { tapBig() } }
        title = label("", 19f, bold = true, centre = true)
        status = label("", 15f, Look.muted, centre = true)
        hint = label("", 15f, Look.amber, centre = true)
        quality = pill { pickQuality() }
        soundPill = pill { sound = !sound; prefs.edit().putBoolean("sound", sound).apply(); show() }

        val tiles = row(tile("Scan QR", Symbol.QR) { scan() }, tile("Wi-Fi", Symbol.WIFI) { pickPhone() }, tile("USB cable", Symbol.USB) { if (cable() != null) shareByCable() else aboutCable() })
        for (i in 0 until 3) tiles.getChildAt(i).layoutParams = size(0, dp(92), 1f, left = if (i == 0) 0 else dp(10))
        home = column(row(quality, soundPill).apply { gravity = Gravity.CENTER }, tiles)
        quality.layoutParams = size(WRAP, dp(46), right = dp(10)); soundPill.layoutParams = size(WRAP, dp(46))
        tiles.layoutParams = size(FILL, WRAP, top = dp(18))

        rows = List(3) { label("", 16f, bold = true).apply { gravity = Gravity.END } }
        tip = label("", 15f, Look.muted, centre = true)
        val stop = label("Stop sharing", 18f, Look.soft, bold = true, centre = true).apply {
            background = tappable(Look.bg, 20, Look.red, 2); isClickable = true; isFocusable = true
            setOnClickListener { ShareService.stop(this@MainActivity) }
        }
        val card = column(*listOf("Connection", "Picture", "Game sound").mapIndexed { i, s ->
            row(label(s, 16f), rows[i].apply { layoutParams = size(0, WRAP, 1f, left = dp(12)) }).apply { minimumHeight = dp(52); setPadding(dp(16), dp(8), dp(16), dp(8)) }
        }.toTypedArray()).apply { background = box(Look.panel, 18) }
        live = column(card, tip, stop)
        card.layoutParams = size(FILL, WRAP); tip.layoutParams = size(FILL, WRAP, top = dp(16), bottom = dp(18)); stop.layoutParams = size(FILL, dp(60))

        val all = column(label("Sajilo Share", 25f, bold = true, centre = true), View(this), big, title, status, hint, View(this), home, live).apply {
            setPadding(dp(20), dp(20), dp(20), dp(20)); gravity = Gravity.CENTER_HORIZONTAL
        }
        all.getChildAt(0).layoutParams = size(FILL, WRAP)
        all.getChildAt(1).layoutParams = size(1, dp(16), 1f); all.getChildAt(6).layoutParams = size(1, dp(20), 1.4f)
        val side = minOf(dp(290), (resources.displayMetrics.widthPixels * 0.78f).toInt(), (resources.displayMetrics.heightPixels * 0.4f).toInt())
        big.layoutParams = size(side, side)
        title.layoutParams = size(FILL, WRAP, top = dp(22)); status.layoutParams = size(FILL, WRAP, top = dp(4)); hint.layoutParams = size(FILL, WRAP, top = dp(10))
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(all, ViewGroup.LayoutParams(FILL, WRAP)) }
        root = FrameLayout(this).apply { setBackgroundColor(Look.bg); addView(scroll) }
        keepClear(root)
        setContentView(root)
        show()
    }

    /** Leaves room for the status bar, the camera hole and the keyboard. */
    private fun keepClear(v: View) = v.setOnApplyWindowInsetsListener { w, i ->
        if (Build.VERSION.SDK_INT >= 30) i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()).let { w.setPadding(it.left, it.top, it.right, it.bottom) }
        else @Suppress("DEPRECATION") w.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
        i
    }

    private fun pill(tap: () -> Unit) = label("", 15f, centre = true).apply {
        background = tappable(Look.panel, 23, Look.line); setPadding(dp(18), 0, dp(18), 0); isClickable = true; isFocusable = true; setOnClickListener { tap() }
    }

    private fun tile(s: String, i: Symbol, tap: () -> Unit) = column(SymbolView(this, i, Look.soft), label(s, 15f, bold = true, centre = true)).apply {
        gravity = Gravity.CENTER; background = tappable(Look.card, 20); isClickable = true; isFocusable = true; contentDescription = s; setOnClickListener { tap() }
        getChildAt(0).layoutParams = size(dp(28), dp(28), bottom = dp(9)); getChildAt(1).layoutParams = size(FILL, WRAP)
    }

    private fun set(v: TextView, s: String, color: Int? = null) {
        if (v.text.toString() != s) v.text = s
        if (color != null && v.currentTextColor != color) v.setTextColor(color)
    }

    private fun show() {
        val s = ShareService.state
        val on = ShareService.sharing
        home.visibility = if (on) View.GONE else View.VISIBLE
        live.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            closeScanner()
            val good = s.phase == MirrorSender.Phase.SENDING
            big.set("Sharing", Symbol.WAVES, true, if (good) Look.green else Look.amber)
            set(title, when (s.phase) { MirrorSender.Phase.SENDING -> "Sharing now"; MirrorSender.Phase.RETRYING -> if (s.width > 0) "Connection lost" else "Not connected yet"; else -> "Connecting" })
            set(status, "to ${ShareService.name.ifEmpty { "Sajilo Live" }}", Look.muted)
            set(hint, if (good) "" else "Open Sajilo Live on the streaming phone and pick Phone (Wi-Fi). Trying again by itself.", Look.amber)
            set(rows[0], if (!good) "Trying again" else if (s.lowered.isEmpty()) "Good" else "Weak: ${s.lowered}", if (good && s.lowered.isEmpty()) Look.green else Look.amber)
            set(rows[1], if (s.width > 0) "${minOf(s.width, s.height)}p, up to ${s.quality.fps} fps" else "Starting")
            val (word, ok) = when (s.sound) {
                MirrorSender.Sound.ON -> "Sending" to true
                MirrorSender.Sound.SILENT -> "Silent so far" to false
                MirrorSender.Sound.OFF -> "Off" to false
                MirrorSender.Sound.OLD_ANDROID -> "Needs Android 10" to false
                MirrorSender.Sound.NO_PERMISSION -> "Not allowed" to false
                MirrorSender.Sound.FAILED -> "Couldn't start" to false
            }
            set(rows[2], word, if (ok) Look.green else Look.amber)
            set(tip, quiet() ?: when (s.sound) {
                MirrorSender.Sound.SILENT -> "Now open your game. If the sound stays silent, this game blocks it: use Speaker mode in Sajilo Live."
                MirrorSender.Sound.NO_PERMISSION -> "For game sound, stop, start again and allow the microphone. Your voice is not recorded."
                else -> "Now open your game and play. Sharing goes on in the background."
            })
        } else {
            val c = cable()
            val t = target
            if (c != null) {
                big.set("Start sharing", Symbol.WAVES, false); set(title, "through the USB cable"); set(status, "Cable connected", Look.green)
            } else if (t != null) {
                val here = finder.found.any { it.name == t.name }
                big.set("Start sharing", Symbol.WAVES, false); set(title, "to ${t.name.ifEmpty { t.host }}")
                set(status, if (here) "Ready on this Wi-Fi" else "Open Sajilo Live there and pick Phone (Wi-Fi)", if (here) Look.green else Look.muted)
            } else {
                big.set("Scan QR code", Symbol.QR, false); set(title, "Connect your streaming phone")
                set(status, "In Sajilo Live, open Sources, Phone (Wi-Fi), Show QR code", Look.muted)
            }
            set(hint, note.ifEmpty { if (s.phase == MirrorSender.Phase.FAILED) s.message else "" }, Look.amber)
            set(quality, "Quality: " + (level?.label ?: "Auto"))
            set(soundPill, if (Build.VERSION.SDK_INT < 29) "Sound needs Android 10" else if (sound) "Game sound: on" else "Game sound: off")
        }
        hint.visibility = if (hint.text.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Why the game may be silent on this phone, or null. */
    private fun quiet(): String? {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return "This phone's media volume is at 0, so you won't hear the game. Turn it up."
        val b = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } ?: return null
        return "The game's sound goes to ${b.productName} over Bluetooth."
    }

    // ------------------------------------------------------------------ choices

    private fun sheet(heading: String, fill: LinearLayout.() -> Unit) {
        sheet?.dismiss()
        val body = column(label(heading, 20f, bold = true)).apply { setPadding(dp(20), dp(22), dp(20), dp(20)); fill() }
        val d = Dialog(this, R.style.Sheet)
        val inner = ScrollView(this).apply { background = box(Look.panel, 26, Look.line); addView(body); isClickable = true }
        val outer = FrameLayout(this).apply {
            addView(inner, FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM).apply { setMargins(dp(8), dp(40), dp(8), dp(8)) })
            setOnClickListener { d.dismiss() }
        }
        keepClear(outer)
        d.setContentView(outer, ViewGroup.LayoutParams(FILL, FILL))
        d.window?.setLayout(FILL, FILL)
        d.show(); sheet = d
    }

    private fun LinearLayout.choice(a: String, b: String, on: Boolean, tap: () -> Unit) {
        val words = column(label(a, 17f, bold = true)).apply { if (b.isNotEmpty()) addView(label(b, 14f, Look.muted)) }
        addView(row(words.apply { layoutParams = size(0, WRAP, 1f) }).apply {
            if (on) addView(SymbolView(context, Symbol.CHECK, Look.soft, 2.4f), size(dp(24), dp(24), left = dp(10)))
            background = tappable(if (on) 0xFF2A171C.toInt() else Look.card, 16, if (on) Look.red else 0); setPadding(dp(16), dp(10), dp(16), dp(10)); minimumHeight = dp(56)
            isClickable = true; isFocusable = true; isSelected = on; setOnClickListener { sheet?.dismiss(); tap() }
        }, size(FILL, WRAP, top = dp(10)))
    }

    private fun pickQuality() = sheet("Quality") {
        fun use(l: SendLevel?) { level = l; prefs.edit().putString("level", l?.name).apply(); show() }
        choice("Auto", "Best choice. This phone starts at ${automatic().label}", level == null) { use(null) }
        val about = mapOf(SendLevel.LIGHT to "Weak phone or slow Wi-Fi", SendLevel.NORMAL to "Most phones", SendLevel.SMOOTH to "Fast games, smoother",
            SendLevel.HIGH to "Strong phone, sharp", SendLevel.MAX to "Very strong phone and fast Wi-Fi")
        SendLevel.entries.forEach { l -> choice(l.label, about[l].orEmpty(), level == l) { use(l) } }
        addView(label("It goes down by itself when the phone gets hot or the Wi-Fi is slow, and comes back later.", 14f, Look.muted), size(FILL, WRAP, top = dp(14)))
    }

    private fun pickPhone() = sheet("Phones on this Wi-Fi") {
        val list = finder.found
        if (list.isEmpty()) addView(label("None found yet. On the streaming phone open Sajilo Live and pick Phone (Wi-Fi). Both phones must be on the same Wi-Fi. No router? Turn on the hotspot on one phone and join it with the other.",
            15f, Look.muted), size(FILL, WRAP, top = dp(10)))
        list.forEach { t -> choice(t.name, "Tap to share", target?.name == t.name) { remember(t); begin(t) } }
        addView(label("Not in the list? Type the address Sajilo Live shows", 14f, Look.muted), size(FILL, WRAP, top = dp(18)))
        val f = EditText(context).apply {
            hint = "192.168.1.20:47800"; setTextColor(Look.text); setHintTextColor(Look.muted); textSize = 17f; isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; background = box(Look.card, 14, Look.line); setPadding(dp(14), 0, dp(14), 0)
        }
        val go = label("Share", 16f, Look.bg, bold = true, centre = true).apply {
            background = tappable(Look.red, 14); isClickable = true; isFocusable = true
            setOnClickListener {
                val s = f.text.toString().trim(); val host = s.substringBefore(':'); val port = s.substringAfter(':', "47800").toIntOrNull() ?: 47_800
                if (host.isNotEmpty() && port in 1..65535) { sheet?.dismiss(); Target(host, host, port).let { remember(it); begin(it) } }
            }
        }
        addView(row(f, go), size(FILL, WRAP, top = dp(8)))
        f.layoutParams = size(0, dp(52), 1f); go.layoutParams = size(dp(92), dp(52), left = dp(10))
    }

    private fun aboutCable() = sheet("USB cable") {
        addView(label("For an Android streaming phone only.\n\n1. In Sajilo Live, pick Phone (USB cable).\n2. Connect both phones with a cable that carries data.\n3. Allow the connection on both phones.\n\nThen Start sharing uses the cable by itself.",
            16f), size(FILL, WRAP, top = dp(12)))
    }

    // ------------------------------------------------------------------ QR code

    private fun scan() {
        note = ""
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openScanner() else requestPermissions(arrayOf(Manifest.permission.CAMERA), ASK_CAMERA)
    }

    private fun openScanner() {
        closeScanner()
        val warn = label("", 15f, Look.amber, centre = true)
        val cam = Scanner(this, { t ->
            val code = PairCode.parse(t)
            val a = code?.best(PairCode.mine())
            if (a == null) warn.text = "That isn't a Sajilo Live code."
            else { closeScanner(); Target(code.name.ifEmpty { a.host }, a.host, a.port).let { remember(it); begin(it) } }
        }, { closeScanner(); note = it; show() })
        val back = FrameLayout(this).apply {
            background = tappable(Look.card, 22); isClickable = true; isFocusable = true; contentDescription = "Back"; setOnClickListener { closeScanner() }
            addView(SymbolView(context, Symbol.BACK, Look.text, 2.2f), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        }
        val w = minOf(resources.displayMetrics.widthPixels - dp(40), (resources.displayMetrics.heightPixels * 0.42f).toInt())
        val page = column(row(back, label("Scan QR code", 21f, bold = true)), cam,
            label("Point the camera at the QR code in Sajilo Live on your streaming phone.", 17f, centre = true), label("Sources, Phone (Wi-Fi), Show QR code", 15f, Look.muted, centre = true), warn).apply {
            setBackgroundColor(Look.bg); setPadding(dp(20), dp(16), dp(20), dp(20)); gravity = Gravity.CENTER_HORIZONTAL; isClickable = true
        }
        (page.getChildAt(0) as LinearLayout).let { r -> r.layoutParams = size(FILL, WRAP); back.layoutParams = size(dp(44), dp(44), right = dp(12)) }
        cam.layoutParams = size(w, w * 4 / 3, top = dp(20))
        for (i in 2..4) page.getChildAt(i).layoutParams = size(FILL, WRAP, top = dp(if (i == 2) 20 else 10))
        root.addView(page, FrameLayout.LayoutParams(FILL, FILL))
        camera = cam; scanner = page
        if (Build.VERSION.SDK_INT >= 33) onBack = OnBackInvokedCallback { closeScanner() }.also { onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it) }
    }

    private var onBack: Any? = null

    private fun closeScanner() {
        if (Build.VERSION.SDK_INT >= 33) (onBack as? OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        onBack = null
        camera?.close(); camera = null; scanner?.let { root.removeView(it) }; scanner = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (scanner != null) closeScanner() else @Suppress("DEPRECATION") super.onBackPressed() }

    private companion object { const val ASK_SCREEN = 1; const val ASK_SOUND = 2; const val ASK_CAMERA = 3; const val ASK_NOTE = 4 }
}
