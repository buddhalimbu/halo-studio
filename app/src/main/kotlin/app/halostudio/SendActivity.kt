package app.halostudio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.halostudio.capture.mirror.MirrorProtocol
import app.halostudio.capture.mirror.MirrorSender
import app.halostudio.ui.LiveRed
import app.halostudio.ui.StudioTheme
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * "Halo Send": open this on the phone you play on. It finds Halo Studio phones on the same
 * Wi-Fi and sends this screen (and game sound on Android 10+) to the one you pick.
 */
class SendActivity : ComponentActivity() {

    data class Studio(val name: String, val host: String, val port: Int)

    private val found = MutableStateFlow<List<Studio>>(emptyList())
    private var discovery: NsdManager.DiscoveryListener? = null
    private val main = Handler(Looper.getMainLooper())
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var pending: Pending? = null

    private data class Pending(val host: String, val port: Int, val settings: MirrorSender.Settings)

    private val askCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val p = pending ?: return@registerForActivityResult
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) ScreenSendService.start(this, r.resultCode, data, p.host, p.port, p.settings)
        pending = null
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
                            Studio(info.serviceName, host, info.port)).sortedBy { it.name }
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
        var quality by remember { mutableStateOf(1080) }
        var fps by remember { mutableStateOf(60) }
        var sound by remember { mutableStateOf(true) }
        val sending = state.phase == MirrorSender.Phase.CONNECTING || state.phase == MirrorSender.Phase.SENDING ||
            state.phase == MirrorSender.Phase.RETRYING
        fun settings() = MirrorSender.Settings(quality, fps, if (quality >= 1080) 8_000_000 else 5_000_000, sound)

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Send this phone's screen", style = MaterialTheme.typography.headlineSmall)
                Text("Use this on the phone you play on. Open Sajilo Live on the other phone, pick " +
                    "\"Android phone (Wi-Fi)\" as the game input, and keep both phones on the same Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium)
                if (sending) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(state.message, style = MaterialTheme.typography.titleSmall)
                            if (state.width > 0) Text("${state.width} x ${state.height}" + if (state.sound) ", with game sound" else ", no game sound",
                                style = MaterialTheme.typography.bodySmall)
                            Button(onClick = { ScreenSendService.stop(this@SendActivity) },
                                colors = ButtonDefaults.buttonColors(containerColor = LiveRed), modifier = Modifier.fillMaxWidth()) { Text("Stop sending") }
                        }
                    }
                    return@Column
                }
                if (state.message.isNotEmpty() && state.phase != MirrorSender.Phase.STOPPED) Text(state.message, color = LiveRed)
                Text("Quality", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(720, 1080).forEach { q -> FilterChip(quality == q, { quality = q }, label = { Text("${q}p") }) }
                    listOf(30, 60).forEach { f -> FilterChip(fps == f, { fps = f }, label = { Text("$f fps") }) }
                }
                if (Build.VERSION.SDK_INT >= 29) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Send game sound", Modifier.weight(1f))
                    Switch(sound, { sound = it })
                } else Text("Game sound needs Android 10 or newer on this phone; the picture still works.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Studios on this Wi-Fi", style = MaterialTheme.typography.labelLarge)
                if (studios.isEmpty()) Text("Looking... Make sure Sajilo Live is open on the other phone with \"Android phone (Wi-Fi)\" picked.",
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
