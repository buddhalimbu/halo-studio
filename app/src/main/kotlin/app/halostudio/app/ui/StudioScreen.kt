package app.halostudio.app.ui

import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.halostudio.app.session.GameInput
import app.halostudio.app.session.StudioSession
import app.halostudio.core.AudioState
import app.halostudio.core.ConnectionState
import app.halostudio.core.FitMode
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.NRect
import app.halostudio.core.Presets
import app.halostudio.core.Resolution
import app.halostudio.core.Shape
import app.halostudio.core.SourceStatus
import app.halostudio.streaming.LiveState
import app.halostudio.streaming.VideoEncoder
import kotlinx.coroutines.delay

@Composable
fun StudioScreen(session: StudioSession, onQuit: () -> Unit) {
    val scene by session.scene.collectAsState()
    val selected by session.selectedLayer.collectAsState()
    val live by session.engine.stats.collectAsState()
    var adjust by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    val config = LocalConfiguration.current
    val wide = config.screenWidthDp > config.screenHeightDp
    val view = androidx.compose.ui.platform.LocalView.current
    // keep the facecam upright when the studio phone is turned
    LaunchedEffect(config.orientation) { view.display?.rotation?.let { session.facecam.setTargetRotation(it) } }

    Column(Modifier.fillMaxSize().background(Halo.bg).safeDrawingPadding()) {
        TopBar(live.state, live.startedAtMs, live.bitrateKbps, onQuit)
        val preview = @Composable { m: Modifier ->
            Column(m) {
                PreviewEditor(session, scene, selected, adjust, Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = !adjust, onClick = { adjust = false }, label = { Text("Move / resize") })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = adjust, onClick = { adjust = true }, label = { Text("Pan / zoom inside") })
                }
            }
        }
        val panels = @Composable { m: Modifier ->
            Column(m) {
                TabRow(selectedTabIndex = tab, containerColor = Halo.bg, contentColor = Halo.text) {
                    listOf("Sources", "Layer", "Audio", "Go live").forEachIndexed { i, t ->
                        Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) })
                    }
                }
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (tab) {
                        0 -> SourcesPanel(session)
                        1 -> LayerPanel(session, scene.layers.firstOrNull { it.id == selected })
                        2 -> AudioPanel(session)
                        else -> LivePanel(session)
                    }
                }
            }
        }
        if (wide) Row(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            preview(Modifier.weight(1.2f).fillMaxHeight().padding(8.dp))
            panels(Modifier.weight(1f).fillMaxHeight())
        } else Column(Modifier.fillMaxSize()) {
            val portrait = scene.orientation == app.halostudio.core.Orientation.PORTRAIT
            preview(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                .then(if (portrait) Modifier.fillMaxWidth(0.55f).align(Alignment.CenterHorizontally) else Modifier))
            panels(Modifier.weight(1f))
        }
    }
}

// ---------------------------------------------------------------------------------- top bar

@Composable
private fun TopBar(state: LiveState, startedAt: Long, kbps: Int, onQuit: () -> Unit) {
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(state) { while (true) { now = android.os.SystemClock.elapsedRealtime(); delay(500) } }
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(0.35f, 1f,
        infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a")
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("HALO", color = Halo.accent, fontWeight = FontWeight.Black, fontSize = 20.sp, letterSpacing = 3.sp)
        Text(" STUDIO", color = Halo.text, fontWeight = FontWeight.Light, fontSize = 20.sp, letterSpacing = 3.sp)
        Spacer(Modifier.weight(1f))
        val (label, color) = when (state) {
            LiveState.LIVE -> "LIVE" to Halo.live
            LiveState.CONNECTING -> "CONNECTING" to Halo.warn
            LiveState.RECONNECTING -> "RECONNECTING" to Halo.warn
            LiveState.FAILED -> "FAILED" to Halo.live
            LiveState.RECORDING_ONLY -> "REC" to Halo.live
            LiveState.IDLE -> "OFFLINE" to Halo.muted
        }
        Row(Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).alpha(if (state == LiveState.IDLE) 1f else pulse).background(color, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(label, color = color, style = androidx.compose.material3.MaterialTheme.typography.labelMedium)
            if (state != LiveState.IDLE && startedAt > 0) {
                val s = (now - startedAt) / 1000
                Text("  %d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60), color = Halo.text, fontFamily = Halo.mono, fontSize = 12.sp)
                if (kbps > 0) Text("  ${kbps} kbps", color = Halo.muted, fontFamily = Halo.mono, fontSize = 12.sp)
            }
        }
        IconButton(onClick = onQuit) { Icon(Icons.Filled.PowerSettingsNew, "Quit studio", tint = Halo.muted) }
    }
}

// ---------------------------------------------------------------------------------- cards

@Composable
private fun Card(title: String, trailing: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Halo.surface)
        .border(1.dp, Halo.line, RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = Halo.text)
            Spacer(Modifier.weight(1f)); trailing?.invoke()
        }
        content()
    }
}

@Composable
private fun StatusDot(state: ConnectionState) {
    val c by animateColorAsState(when (state) {
        ConnectionState.CONNECTED -> Halo.good
        ConnectionState.CONNECTING, ConnectionState.WAITING -> Halo.warn
        ConnectionState.ERROR -> Halo.live
        ConnectionState.OFF -> Halo.muted
    }, label = "dot")
    Box(Modifier.size(10.dp).background(c, CircleShape))
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label.uppercase(), color = Halo.muted, fontSize = 10.sp, letterSpacing = 1.sp)
        Text(value, color = Halo.text, fontFamily = Halo.mono, fontSize = 14.sp)
    }
}

@Composable
private fun SourceStatusCard(title: String, status: SourceStatus, onReconnect: () -> Unit, extra: (@Composable () -> Unit)? = null) {
    Card(title, trailing = {
        OutlinedButton(onClick = onReconnect) { Icon(Icons.Filled.Refresh, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Reconnect") }
    }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(status.state)
            Spacer(Modifier.width(8.dp))
            Text(when (status.state) {
                ConnectionState.CONNECTED -> "Connected" + if (status.device.isNotBlank()) " · ${status.device}" else ""
                ConnectionState.CONNECTING -> "Connecting…"
                ConnectionState.WAITING -> "Waiting for device"
                ConnectionState.ERROR -> "Problem"
                ConnectionState.OFF -> "Off"
            }, color = Halo.text)
        }
        Row(Modifier.fillMaxWidth()) {
            Stat("Resolution", if (status.width > 0) "${status.width}×${status.height}" else "—", Modifier.weight(1f))
            Stat("FPS", if (status.fps > 0) "%.0f".format(status.fps) else "—", Modifier.weight(1f))
            Stat("Audio", when (status.audio) {
                AudioState.RECEIVING -> "Receiving"; AudioState.WAITING -> "Waiting"; AudioState.MUTED -> "Muted on device"
                AudioState.BLOCKED -> "Blocked"; AudioState.NONE -> "None"
            }, Modifier.weight(1f))
        }
        if (status.codec.isNotBlank() || status.bitrateKbps > 0)
            Text("${status.codec}  ${if (status.bitrateKbps > 0) "${status.bitrateKbps} kbps in" else ""}", color = Halo.muted, fontSize = 12.sp, fontFamily = Halo.mono)
        if (status.message.isNotBlank()) Text(status.message, color = if (status.state == ConnectionState.ERROR) Halo.live else Halo.muted, fontSize = 13.sp)
        extra?.invoke()
    }
}

// ---------------------------------------------------------------------------------- sources

@Composable
private fun SourcesPanel(session: StudioSession) {
    val input by session.gameInput.collectAsState()
    val airplay by session.airplay.status.collectAsState()
    val hdmi by session.hdmi.status.collectAsState()
    val cam by session.facecam.status.collectAsState()
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) runCatching {
            val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, _, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.isMutableRequired = false
            }
            session.setBanner(bmp)
        }
    }
    var text by remember { mutableStateOf("") }

    Text("GAME SCREEN", color = Halo.muted, fontSize = 11.sp, letterSpacing = 1.5.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GameInput.entries.forEach { g -> FilterChip(selected = input == g, onClick = { session.selectGameInput(g) }, label = { Text(g.label) }) }
    }
    if (input == GameInput.AIRPLAY) SourceStatusCard("iPhone · AirPlay mirroring", airplay, onReconnect = { session.airplay.restart() }) {
        Text("1. Same Wi‑Fi as this phone.  2. iPhone: Control Centre > Screen Mirroring > Halo Studio.  " +
            "3. Turn the iPhone sideways in your game for a full-width picture.", color = Halo.muted, fontSize = 12.sp)
    } else SourceStatusCard("HDMI capture card", hdmi, onReconnect = { session.hdmi.restart() }) {
        Text("Game device HDMI out → capture card → USB‑C on this phone. Sound comes through the card when it has USB audio.",
            color = Halo.muted, fontSize = 12.sp)
    }

    SourceStatusCard("Facecam", cam, onReconnect = { session.facecam.restart() }) {
        OutlinedButton(onClick = { session.facecam.switchCamera() }) {
            Icon(Icons.Filled.Cameraswitch, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Switch camera")
        }
    }

    Card("Banner, images and text") {
        Button(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
            Text("Choose banner image (PNG / JPG)")
        }
        OutlinedTextField(text, { text = it }, label = { Text("Text overlay") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedButton(enabled = text.isNotBlank(), onClick = { session.addText(text.trim()); text = "" }) { Text("Add text to scene") }
    }
}

// ---------------------------------------------------------------------------------- layer

@Composable
private fun LayerPanel(session: StudioSession, layer: Layer?) {
    val scene by session.scene.collectAsState()
    Card("Layout") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Presets.all.forEach { p -> FilterChip(selected = scene.id == p.id, onClick = { session.applyPreset(p) },
                label = { Text(p.name.substringBefore(" ·") + " " + p.name.substringAfter("· ").take(14), fontSize = 11.sp) }) }
        }
    }
    Card("Layers") {
        scene.layers.reversed().forEach { l ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (l.id == layer?.id) Halo.accent.copy(alpha = 0.14f) else Color.Transparent)
                .clickable { session.selectedLayer.value = l.id }.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(l.name, color = Halo.text, modifier = Modifier.weight(1f))
                IconButton(onClick = { session.updateLayer(l.id) { it.copy(visible = !it.visible) } }) {
                    Icon(if (l.visible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, "Show or hide", tint = Halo.muted)
                }
                IconButton(onClick = { session.scene.value = session.scene.value.moveUp(l.id) }) { Icon(Icons.Filled.ArrowUpward, "Bring forward", tint = Halo.muted) }
                IconButton(onClick = { session.scene.value = session.scene.value.moveDown(l.id) }) { Icon(Icons.Filled.ArrowDownward, "Send back", tint = Halo.muted) }
                if (l.id.startsWith("text-")) IconButton(onClick = { session.removeLayer(l.id) }) { Icon(Icons.Filled.Delete, "Remove", tint = Halo.muted) }
            }
        }
    }
    if (layer == null) { Text("Tap a layer in the preview to edit it.", color = Halo.muted); return }
    val up = { f: (Layer) -> Layer -> session.updateLayer(layer.id, f) }

    Card("${layer.name} · fill") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FitMode.entries.forEach { m -> FilterChip(selected = layer.fit == m, onClick = { up { it.copy(fit = m) } },
                label = { Text(when (m) { FitMode.FILL -> "Fill (no bars)"; FitMode.FIT -> "Fit whole"; FitMode.STRETCH -> "Stretch" }) }) }
        }
        LabeledSlider("Zoom", layer.zoom, 1f..4f, "%.1f×") { z -> up { it.copy(zoom = z) } }
        LabeledSlider("Pan left / right", layer.panX, -1f..1f, "%.2f") { v -> up { it.copy(panX = v) } }
        LabeledSlider("Pan up / down", layer.panY, -1f..1f, "%.2f") { v -> up { it.copy(panY = v) } }
        OutlinedButton(onClick = { up { it.copy(box = NRect.FULL) } }) { Text("Fill entire canvas") }
    }
    Card("Crop source") {
        LabeledSlider("Left", layer.crop.left, 0f..0.45f, "%.0f%%", 100f) { v -> up { it.copy(crop = it.crop.copy(left = v)) } }
        LabeledSlider("Right", 1f - layer.crop.right, 0f..0.45f, "%.0f%%", 100f) { v -> up { it.copy(crop = it.crop.copy(right = 1f - v)) } }
        LabeledSlider("Top", layer.crop.top, 0f..0.45f, "%.0f%%", 100f) { v -> up { it.copy(crop = it.crop.copy(top = v)) } }
        LabeledSlider("Bottom", 1f - layer.crop.bottom, 0f..0.45f, "%.0f%%", 100f) { v -> up { it.copy(crop = it.crop.copy(bottom = 1f - v)) } }
        OutlinedButton(onClick = { up { it.copy(crop = NRect.FULL, zoom = 1f, panX = 0f, panY = 0f) } }) { Text("Reset crop and zoom") }
    }
    Card("Look") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Shape.entries.forEach { s -> FilterChip(selected = layer.shape == s, onClick = { up { it.copy(shape = s) } },
                label = { Text(s.name.lowercase().replaceFirstChar { c -> c.uppercase() }) }) }
        }
        if (layer.shape == Shape.ROUNDED) LabeledSlider("Corner radius", layer.cornerRadius, 0f..120f, "%.0f") { v -> up { it.copy(cornerRadius = v) } }
        LabeledSlider("Border", layer.borderWidth, 0f..16f, "%.0f px") { v -> up { it.copy(borderWidth = v) } }
        LabeledSlider("Opacity", layer.opacity, 0.1f..1f, "%.0f%%", 100f) { v -> up { it.copy(opacity = v) } }
        if (layer.kind == LayerKind.VIDEO) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Mirror", color = Halo.text, modifier = Modifier.weight(1f))
            Switch(layer.mirror, { m -> up { it.copy(mirror = m) } })
        }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, fmt: String, scale: Float = 1f, onChange: (Float) -> Unit) {
    Column {
        Row { Text(label, color = Halo.muted, fontSize = 12.sp, modifier = Modifier.weight(1f)); Text(fmt.format(value * scale), color = Halo.text, fontSize = 12.sp, fontFamily = Halo.mono) }
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range, modifier = Modifier.height(32.dp))
    }
}

// ---------------------------------------------------------------------------------- audio

@Composable
private fun AudioPanel(session: StudioSession) {
    val channels by session.mixer.channels.collectAsState()
    Card("Audio mixer") {
        if (channels.isEmpty()) Text("No audio inputs.", color = Halo.muted)
        channels.forEach { ch ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(ch.label, color = Halo.text, modifier = Modifier.weight(1f))
                    Text(if (ch.live) "signal" else "silent", color = if (ch.live) Halo.good else Halo.muted, fontSize = 11.sp)
                    IconButton(onClick = { session.mixer.setMuted(ch.id, !ch.muted) }) {
                        Icon(if (ch.muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp, "Mute", tint = if (ch.muted) Halo.live else Halo.text)
                    }
                }
                Meter(ch.level)
                LabeledSlider("Volume", ch.gain, 0f..2f, "%.0f%%", 100f) { session.mixer.setGain(ch.id, it) }
            }
        }
    }
}

@Composable
private fun Meter(level: Float) {
    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(Halo.surfaceHigh)) {
        Box(Modifier.fillMaxWidth(level.coerceIn(0f, 1f)).fillMaxHeight().background(
            if (level > 0.9f) Halo.live else if (level > 0.6f) Halo.warn else Halo.good))
    }
}

// ---------------------------------------------------------------------------------- live

private enum class Destination(val label: String, val server: String, val help: String) {
    YOUTUBE("YouTube", "rtmps://a.rtmps.youtube.com/live2", "YouTube Studio > Create > Go live > Stream: copy the stream key."),
    FACEBOOK("Facebook", "rtmps://live-api-s.facebook.com:443/rtmp", "Facebook > Live video > Streaming software: copy the stream key."),
    TIKTOK("TikTok", "", "TikTok gives a server URL and stream key only to accounts with LIVE streaming-software access. Paste both."),
    CUSTOM("Custom RTMP", "", "Any rtmp:// or rtmps:// server URL and key."),
}

@Composable
private fun LivePanel(session: StudioSession) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("live", 0) }
    val stats by session.engine.stats.collectAsState()
    val format by session.format.collectAsState()
    var dest by remember { mutableStateOf(Destination.valueOf(prefs.getString("dest", "YOUTUBE")!!)) }
    var server by remember { mutableStateOf(prefs.getString("server_${dest.name}", dest.server)!!) }
    var key by remember { mutableStateOf(prefs.getString("key_${dest.name}", "")!!) }
    var kbps by remember { mutableIntStateOf(prefs.getInt("kbps", 4500)) }
    var record by remember { mutableStateOf(prefs.getBoolean("record", false)) }
    val idle = stats.state == LiveState.IDLE

    Card("Destination") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Destination.entries.forEach { d -> FilterChip(selected = dest == d, enabled = idle, onClick = {
                dest = d; server = prefs.getString("server_${d.name}", d.server)!!; key = prefs.getString("key_${d.name}", "")!!
            }, label = { Text(d.label, fontSize = 12.sp) }) }
        }
        Text(dest.help, color = Halo.muted, fontSize = 12.sp)
        OutlinedTextField(server, { server = it.trim() }, label = { Text("Server URL") }, singleLine = true, enabled = idle,
            modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        OutlinedTextField(key, { key = it.trim() }, label = { Text("Stream key") }, singleLine = true, enabled = idle,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    }
    Card("Quality") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Resolution.entries.forEach { r ->
                val ok = remember(r, format.fps) { VideoEncoder.supports(r.longSide, r.shortSide, format.fps) }
                FilterChip(selected = format.resolution == r, enabled = idle && ok, onClick = { session.format.value = format.copy(resolution = r) }, label = { Text(r.label) })
            }
            listOf(30, 60).forEach { fps ->
                val ok = remember(fps, format.resolution) { VideoEncoder.supports(format.resolution.longSide, format.resolution.shortSide, fps) }
                FilterChip(selected = format.fps == fps, enabled = idle && ok, onClick = { session.format.value = format.copy(fps = fps) }, label = { Text("$fps fps") })
            }
        }
        LabeledSlider("Video bitrate", kbps.toFloat(), 1500f..9000f, "%.0f kbps") { kbps = (it / 100).toInt() * 100 }
        Text("Suggested: 720p30 ≈ 3000, 720p60 / 1080p30 ≈ 4500, 1080p60 ≈ 6000–9000. Your upload speed must be higher.", color = Halo.muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Also record to phone (Movies/Halo Studio)", color = Halo.text, modifier = Modifier.weight(1f))
            Switch(record, { record = it }, enabled = idle)
        }
    }

    if (stats.message.isNotBlank()) Text(stats.message, color = if (stats.state == LiveState.FAILED) Halo.live else Halo.muted)
    if (!idle) Row(Modifier.fillMaxWidth()) {
        Stat("Sending", "${stats.bitrateKbps} kbps", Modifier.weight(1f))
        Stat("Target", "${stats.targetKbps} kbps", Modifier.weight(1f))
        Stat("Dropped", "${stats.droppedFrames}", Modifier.weight(1f))
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (idle) {
            val url = if (server.isBlank() || key.isBlank()) null else server.trimEnd('/') + "/" + key
            Button(enabled = url != null || record, onClick = {
                prefs.edit().putString("dest", dest.name).putString("server_${dest.name}", server).putString("key_${dest.name}", key)
                    .putInt("kbps", kbps).putBoolean("record", record).apply()
                session.goLive(url, kbps, record)
            }, colors = ButtonDefaults.buttonColors(containerColor = Halo.live), shape = RoundedCornerShape(50),
                modifier = Modifier.weight(1f).height(52.dp)) {
                Text(if (url != null) "GO LIVE" else "RECORD ONLY", fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
            }
        } else {
            OutlinedButton(onClick = { session.engine.reconnect() }, modifier = Modifier.height(52.dp)) { Text("Reconnect") }
            Button(onClick = { session.endLive() }, colors = ButtonDefaults.buttonColors(containerColor = Halo.surfaceHigh),
                shape = RoundedCornerShape(50), modifier = Modifier.weight(1f).height(52.dp)) { Text("END STREAM", color = Halo.live, fontWeight = FontWeight.Bold) }
        }
    }
}
