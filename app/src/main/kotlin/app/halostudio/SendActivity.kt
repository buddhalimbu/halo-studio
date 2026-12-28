package app.halostudio

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.halostudio.capture.mirror.MirrorProtocol
import app.halostudio.Studio.Companion.studio
import app.halostudio.capture.mirror.MirrorSender
import app.halostudio.capture.mirror.PairCode
import app.halostudio.capture.mirror.SendLevel
import app.halostudio.capture.mirror.UsbCable
import app.halostudio.ui.QrScanner
import app.halostudio.ui.LiveRed
import app.halostudio.ui.StudioTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * "Halo Send": open this on the phone you play on. It finds Halo Studio phones on the same
 * Wi-Fi and sends this screen (and game sound on Android 10+) to the one you pick.
 */
class SendActivity : ComponentActivity() {

    data class Found(val name: String, val host: String, val port: Int)

    private val found = MutableStateFlow<List<Found>>(emptyList())
    private var discovery: NsdManager.DiscoveryListener? = null
    private val main = Handler(Looper.getMainLooper())
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var pending: Pending? = null

    private data class Pending(val host: String, val port: Int, val settings: MirrorSender.Settings)

    private val askCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val p = pending ?: return@registerForActivityResult
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) freePhone()
        if (r.resultCode == RESULT_OK && data != null) ScreenSendService.start(this, r.resultCode, data, p.host, p.port, p.settings)
        pending = null
    }

    private var scanning by mutableStateOf(false)
    private var note by mutableStateOf("")

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { freePhone(); scanning = true } else note = "Allow the camera to scan the code, or pick the phone from the list."
    }

    /** The studio rests first, because many phones can't run the front and back camera together. */
    private fun scan() {
        note = ""
        if (studio().isBroadcasting) { note = "End the stream on this phone first."; return }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) askCamera.launch(Manifest.permission.CAMERA)
        else { freePhone(); scanning = true }
    }

    private fun scanned(text: String, s: MirrorSender.Settings) {
        if (!scanning) return
        val code = PairCode.parse(text)
        if (code == null) { note = "That isn't a Sajilo Live code. Open the code on the streaming phone: Sources, Phone (Wi-Fi), Show QR code."; return }
        val to = code.best(PairCode.mine()) ?: return
        scanning = false; note = ""
        begin(to.host, to.port, s)
    }

    private val askSound = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askScreen() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { StudioTheme { SendScreen() } }
    }

    override fun onStart() { super.onStart(); discover() }
    override fun onStop() { stopDiscovery(); super.onStop() }

    private fun begin(host: String, port: Int, s: MirrorSender.Settings) {
        pending = Pending(host, port, s)
        if (s.sound && Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askSound.launch(Manifest.permission.RECORD_AUDIO)
        } else askScreen()
    }

    /**
     * This is the game phone now: the studio's camera, microphone and mirroring stop, so the game
     * gets its own sound, voice chat and speed back. They start again when the studio is opened
     * after sending. A running stream or recording is left alone.
     */
    private fun freePhone() {
        if (studio().isBroadcasting) return
        studio().stopStudio()
        StudioService.stop(this)
    }

    /** Why the game may be silent on this phone, or null. */
    private fun quietHere(): String? {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return "This phone's media volume is at 0, so you won't hear the game. Turn it up with the volume buttons."
        val bt = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } ?: return null
        return "This phone's sound is going to ${bt.productName} over Bluetooth."
    }

    private fun autoLevel(): SendLevel {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val m = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return SendLevel.forPhone(m.totalMem / 1_073_741_824f, am.isLowRamDevice)
    }

    private fun askScreen() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        askCapture.launch(mpm.createScreenCaptureIntent())
    }

    // ------------------------------------------------------------------ discovery

    private fun nsd() = getSystemService(Context.NSD_SERVICE) as NsdManager

    private fun discover() {
        if (discovery != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { main.post { discovery = null } }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) { main.post { resolveQueue.add(info); resolveNext() } }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { found.value = found.value.filterNot { it.name == info.serviceName } }
            }
        }
        discovery = l
        runCatching { nsd().discoverServices(MirrorProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    private fun stopDiscovery() {
        val l = discovery ?: return
        discovery = null
        runCatching { nsd().stopServiceDiscovery(l) }
    }

    /** Older Android resolves one service at a time. */
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val next = resolveQueue.removeFirstOrNull() ?: return
        resolving = true
        runCatching {
            nsd().resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { main.post { resolving = false; resolveNext() } }
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress
                    main.post {
                        if (host != null) found.value = (found.value.filterNot { it.name == info.serviceName } +
                            Found(info.serviceName, host, info.port)).sortedBy { it.name }
                        resolving = false; resolveNext()
                    }
                }
            })
        }.onFailure { resolving = false }
    }

    // ------------------------------------------------------------------ screen

    @Composable
    private fun SendScreen() {
        val studios by found.collectAsState()
        val state by ScreenSendService.state.collectAsState()
        var manual by remember { mutableStateOf("") }
        val prefs = remember { getSharedPreferences("send", Context.MODE_PRIVATE) }
        // null = automatic
        var picked by remember { mutableStateOf(SendLevel.entries.firstOrNull { it.name == prefs.getString("level", null) }) }
        fun pick(l: SendLevel?) { picked = l; prefs.edit().putString("level", l?.name).apply() }
        val auto = remember { autoLevel() }
        var sound by remember { mutableStateOf(true) }
        var quiet by remember { mutableStateOf(quietHere()) }
        LaunchedEffect(Unit) { while (true) { delay(1000); quiet = quietHere() } }
        val sending = state.phase == MirrorSender.Phase.CONNECTING || state.phase == MirrorSender.Phase.SENDING ||
            state.phase == MirrorSender.Phase.RETRYING
        fun settings() = MirrorSender.Settings(picked ?: auto, sound)
        var cable by remember { mutableStateOf(UsbCable.studio(this@SendActivity)) }
        LaunchedEffect(Unit) { while (true) { delay(1000); cable = UsbCable.studio(this@SendActivity) } }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Send this phone's screen", style = MaterialTheme.typography.headlineSmall)
                Text("Use this on the phone you play on. Open Sajilo Live on the other phone, pick " +
                    "\"Phone (Wi-Fi)\" as the game input, and keep both phones on the same Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium)
                if (sending) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(state.message, style = MaterialTheme.typography.titleSmall)
                            if (state.width > 0) Text("${state.width} x ${state.height}, up to ${state.quality.fps} fps" +
                                if (state.lowered.isEmpty()) "" else ". Lowered for now because ${state.lowered}",
                                style = MaterialTheme.typography.bodySmall)
                            Text(when (state.sound) {
                                MirrorSender.Sound.ON -> "Game sound: sending"
                                MirrorSender.Sound.SILENT -> "Game sound: silent. Start the game; if it stays silent, this game blocks sound sharing. Use Speaker mode on the streaming phone."
                                MirrorSender.Sound.OFF -> "Game sound: turned off"
                                MirrorSender.Sound.OLD_ANDROID -> "Game sound: needs Android 10 or newer on this phone. Use Speaker mode on the streaming phone."
                                MirrorSender.Sound.NO_PERMISSION -> "Game sound: not allowed. Stop, send again and allow the Microphone permission."
                                MirrorSender.Sound.FAILED -> "Game sound: couldn't start. Stop and send again."
                            }, style = MaterialTheme.typography.bodySmall)
                            Text("You hear the game on this phone as usual. Use earphones here, so the streaming phone's mic doesn't pick the game up a second time.",
                                style = MaterialTheme.typography.bodySmall)
                            quiet?.let { Text(it, color = LiveRed, style = MaterialTheme.typography.bodySmall) }
                            Button(onClick = { ScreenSendService.stop(this@SendActivity) },
                                colors = ButtonDefaults.buttonColors(containerColor = LiveRed), modifier = Modifier.fillMaxWidth()) { Text("Stop sending") }
                        }
                    }
                    return@Column
                }
                if (state.message.isNotEmpty() && state.phase != MirrorSender.Phase.STOPPED) Text(state.message, color = LiveRed)
                Text("Quality", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(picked == null, { pick(null) }, label = { Text("Automatic") })
                    SendLevel.entries.forEach { l ->
                        FilterChip(picked == l, { pick(l) }, label = { Text(if (l == SendLevel.LIGHT) "Light (${l.label})" else l.label) })
                    }
                }
                Text((if (picked == null) "This phone starts at ${auto.label}. " else "") +
                    "If the game feels slow, pick Light. The quality also goes down by itself when the phone gets hot or the Wi-Fi is slow, and comes back later.",
                    style = MaterialTheme.typography.bodySmall)
                if (Build.VERSION.SDK_INT >= 29) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Send game sound", Modifier.weight(1f))
                    Switch(sound, { sound = it })
                } else Text("Game sound needs Android 10 or newer on this phone; the picture still works.",
                    style = MaterialTheme.typography.bodySmall)
                quiet?.let { Text(it, color = LiveRed, style = MaterialTheme.typography.bodySmall) }
                if (note.isNotEmpty()) Text(note, color = LiveRed, style = MaterialTheme.typography.bodySmall)
                Text("Quick connect", style = MaterialTheme.typography.labelLarge)
                if (scanning) {
                    Text("Point the camera at the QR code on the streaming phone.", style = MaterialTheme.typography.bodySmall)
                    QrScanner(onText = { scanned(it, settings()) }, onProblem = { scanning = false; note = it })
                    OutlinedButton(onClick = { scanning = false }, modifier = Modifier.fillMaxWidth()) { Text("Cancel scanning") }
                } else OutlinedButton(onClick = { scan() }, modifier = Modifier.fillMaxWidth()) { Text("Scan QR code") }
                val c = cable
                if (c == null) Text("USB cable: pick \"Phone (USB cable)\" on the streaming phone, then connect both phones. A send button shows here.",
                    style = MaterialTheme.typography.bodySmall)
                else Button(onClick = {
                    if (UsbCable.allowed(this@SendActivity, c)) begin(MirrorSender.CABLE, 0, settings())
                    else { UsbCable.askFor(this@SendActivity, c); note = "Allow the USB connection, then tap the button again." }
                }, modifier = Modifier.fillMaxWidth()) { Text("Send through the USB cable") }
                Text("Studios on this Wi-Fi", style = MaterialTheme.typography.labelLarge)
                if (studios.isEmpty()) Text("Looking... Make sure Sajilo Live is open on the other phone with \"Phone (Wi-Fi)\" picked.",
                    style = MaterialTheme.typography.bodySmall)
                studios.forEach { s ->
                    OutlinedButton(onClick = { begin(s.host, s.port, settings()) }, modifier = Modifier.fillMaxWidth()) { Text("Send to ${s.name}") }
                }
                Text("Not listed? Type the address the studio shows", style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(manual, { manual = it.trim() }, singleLine = true, placeholder = { Text("192.168.1.20:47800") },
                        modifier = Modifier.weight(1f))
                    Button(onClick = {
                        val host = manual.substringBefore(':')
                        val port = manual.substringAfter(':', "47800").toIntOrNull() ?: 47_800
                        if (host.isNotEmpty()) begin(host, port, settings())
                    }, modifier = Modifier.padding(start = 8.dp)) { Text("Send") }
                }
            }
        }
    }
}
