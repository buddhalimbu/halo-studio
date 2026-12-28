package app.halostudio.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.halostudio.Studio
import kotlinx.coroutines.delay
import app.halostudio.core.Beauty
import app.halostudio.core.FacecamFrame
import app.halostudio.core.FitMode
import app.halostudio.core.FrameStyle
import app.halostudio.core.FrameCorners
import app.halostudio.core.FrameLook
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.NRect
import app.halostudio.core.Orientation
import app.halostudio.core.Presets
import app.halostudio.core.Resolution
import app.halostudio.core.Shape
import app.halostudio.core.SourceIds
import app.halostudio.core.VideoFilter
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.asImageBitmap

// ---------------------------------------------------------------- Sources

@Composable
fun SourcesPanel(studio: Studio, onRequestScreenCapture: () -> Unit) {
    val game by studio.gameInput.collectAsState()
    val airplay by (if (Studio.GameInput.AIRPLAY.available) studio.airplay.status else studio.mirror.status).collectAsState()
    val mirror by studio.mirror.status.collectAsState()
    val usbPhone by studio.usbPhone.status.collectAsState()
    val hdmi by studio.hdmi.status.collectAsState()
    val screen by studio.screen.status.collectAsState()
    val face by studio.facecam.status.collectAsState()
    val cameraOn by studio.cameraOn.collectAsState()
    val hasPhoto by studio.facecamPhoto.collectAsState()
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { studio.setFacecamPhoto(it) } }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Game screen input", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Studio.GameInput.entries.forEach { g ->
                FilterChip(selected = game == g, onClick = { studio.selectGame(g) }, enabled = g.available, label = { Text(g.label) })
            }
        }
        if (!Studio.GameInput.AIRPLAY.available)
            Text("iPhone mirroring (AirPlay) needs Android 8.0 or newer on this phone.", style = MaterialTheme.typography.bodySmall)
        when (game) {
            Studio.GameInput.AIRPLAY -> {
                SourceStatusCard("iPhone screen mirroring", airplay, onReconnect = studio::reconnectGame)
                Text("Screen Mirroring moves the sound off the iPhone. To keep hearing the game on the iPhone, open Sajilo Live there, tap " +
                    "\"Send this iPhone's screen\" and pick \"Phone (Wi-Fi)\" here instead.", style = MaterialTheme.typography.bodySmall)
            }
            Studio.GameInput.ANDROID -> {
                SourceStatusCard("Game phone over Wi-Fi", mirror, onReconnect = studio::reconnectGame)
                Text("On the game phone (Android or iPhone), install Sajilo Live, open it and tap \"Send this phone's screen\" at the bottom of Sources. " +
                    "Both phones need the same Wi-Fi (or the game phone can join this phone's hotspot). Then pick this phone in its list.",
                    style = MaterialTheme.typography.bodySmall)
                PairButton(studio)
            }
            Studio.GameInput.USB_PHONE -> {
                SourceStatusCard("Game phone over USB cable", usbPhone, onReconnect = studio::reconnectGame)
                Text("Android phones only. 1. Connect both phones with a USB cable. 2. Allow the connection on this phone. " +
                    "3. On the game phone open Sajilo Live Beta, tap \"Send this phone's screen\", then \"Send through the USB cable\". " +
                    "Steadier than Wi-Fi and needs no network. This phone's battery also charges the game phone a little.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Studio.GameInput.HDMI -> SourceStatusCard("HDMI capture card", hdmi, onReconnect = studio::reconnectGame)
            Studio.GameInput.SCREEN -> SourceStatusCard("This phone's screen", screen,
                onReconnect = { if (studio.screen.needsPermission) onRequestScreenCapture() else studio.reconnectGame() },
                extraAction = { if (studio.screen.needsPermission) Button(onClick = onRequestScreenCapture) { Text("Allow capture") } })
            Studio.GameInput.NONE -> Text("No game input. Pick one above.", style = MaterialTheme.typography.bodySmall)
        }
        SourceStatusCard("Front camera", face, onReconnect = studio.facecam::restart)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Camera on", modifier = Modifier.weight(1f))
            Switch(cameraOn, { studio.setCameraOn(it) })
        }
        val turn by studio.facecamTurn.collectAsState()
        Label("Rotate facecam")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0, 90, 180, 270).forEach { d -> FilterChip(turn == d, { studio.setFacecamTurn(d) }, label = { Text("$d°") }) }
        }
        Text("0° when this phone stands up. 90° or 270° when it lies on its side, so your face is upright and the picture is wide. 180° if it's upside down.",
            style = MaterialTheme.typography.bodySmall)
        val delay by studio.voiceDelay.collectAsState()
        Label("Voice delay")
        SliderRow("${"%.2f".format(delay / 1000f)} s", delay.toFloat(), 0f..500f) { studio.setVoiceDelay((it / 10f).toInt() * 10) }
        Text("Holds your mic and facecam back so your voice lands on the game moment you're talking about. " +
            "The game picture from another phone arrives a little late; it starts at " +
            "${"%.2f".format(studio.defaultVoiceDelay(game) / 1000f)} s for this input. If you talk before the game moves, raise it; if after, lower it.",
            style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { studio.setVoiceDelay(studio.defaultVoiceDelay(game)) }) { Text("Back to the starting value") }
        BackgroundCard()
        val context = LocalContext.current
        Label("Playing on this phone?")
        Text("Send this phone's screen to another phone running Sajilo Live over Wi-Fi.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { context.startActivity(Intent(context, app.halostudio.SendActivity::class.java)) }) {
            Text("Send this phone's screen")
        }
    }
}

/** Shows a QR code the game phone can scan instead of searching for this phone. */
@Composable
private fun PairButton(studio: Studio) {
    var code by remember { mutableStateOf<String?>(null) }
    var none by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { code = studio.mirror.pairCode()?.text(); none = code == null }) { Text("Show QR code") }
    if (none) Text("This phone isn't on a Wi-Fi network yet. Connect it, or turn on its hotspot, and try again.", style = MaterialTheme.typography.bodySmall)
    code?.let { c ->
        val picture = remember(c) { Qr.picture(c)?.asImageBitmap() }
        AlertDialog(onDismissRequest = { code = null }, confirmButton = { TextButton({ code = null }) { Text("Close") } },
            title = { Text("Scan with the game phone") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (picture != null) Image(picture, contentDescription = "QR code for connecting the game phone", modifier = Modifier.size(260.dp))
                    Text("On the game phone open Sajilo Live Beta, tap \"Send this phone's screen\", then \"Scan QR code\". Both phones must be on the same Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall)
                }
            })
    }
}

/** Phones (Xiaomi above all) stop apps in the background unless battery saving is turned off for them. */
@Composable
private fun BackgroundCard() {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val free = remember(tick) { pm.isIgnoringBatteryOptimizations(context.packageName) }
    Label("Keep running in the background")
    Text(if (free) "Battery saving is off for Sajilo Live, so mirroring and the stream keep going when you switch apps."
         else "Turn off battery saving for Sajilo Live so mirroring doesn't stop when you switch to the game. " +
              "On Xiaomi also set Battery saver to No restrictions and turn on Autostart in the app's settings.",
        style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!free) Button(onClick = {
            @SuppressLint("BatteryLife")
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.packageName))
            runCatching { context.startActivity(i) }.onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
            tick++
        }) { Text("Allow background") }
        OutlinedButton(onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))) }
            tick++
        }) { Text("App settings") }
        if (!free) TextButton(onClick = { tick++ }) { Text("Check again") }
    }
}

// ---------------------------------------------------------------- Layer

@Composable
fun LayerPanel(studio: Studio, selectedId: String?, onSelect: (String?) -> Unit) {
    val scene by studio.scene.collectAsState()
    var showText by remember { mutableStateOf(false) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { studio.addImage(it, false) } }
    val pickBanner = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { studio.addImage(it, true) } }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            scene.layers.asReversed().forEach { l ->
                FilterChip(selected = l.id == selectedId, onClick = { onSelect(l.id) }, label = { Text(l.name + if (!l.visible) " (hidden)" else "") })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showText = true }) { Text("Add text") }
            OutlinedButton(onClick = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Add image") }
            OutlinedButton(onClick = { pickBanner.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Banner") }
        }
        val l = selectedId?.let { scene.layer(it) }
        if (l == null) Text("Tap a layer on the preview, or pick one above.", style = MaterialTheme.typography.bodySmall)
        else LayerControls(l, studio, onRemoved = { onSelect(null) })
    }
    if (showText) TextDialog(onDone = { t -> showText = false; if (t.isNotBlank()) studio.addText(t) }, onCancel = { showText = false })
}

@Composable
private fun LayerControls(l: Layer, studio: Studio, onRemoved: () -> Unit) {
    fun set(f: (Layer) -> Layer) = studio.updateLayer(l.id, f)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(l.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text("Show"); Switch(l.visible, { v -> set { it.copy(visible = v) } })
            Spacer(Modifier.width(8.dp))
            Text("Lock"); Switch(l.locked, { v -> set { it.copy(locked = v) } })
        }
        if (l.kind != LayerKind.TEXT) {
            Label("Fit")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FitMode.entries.forEach { m ->
                    FilterChip(l.fit == m, { set { it.copy(fit = m) } }, label = { Text(when (m) { FitMode.FILL -> "Fill (crop)"; FitMode.FIT -> "Fit"; FitMode.STRETCH -> "Stretch" }) })
                }
            }
            if (l.fit == FitMode.FIT && l.kind == LayerKind.VIDEO)
                SliderRow("Fit ${Math.round((1 - l.fillAmount) * 100)}% / Fill ${Math.round(l.fillAmount * 100)}%", l.fillAmount, 0f..1f) { v ->
                    set { it.copy(fillAmount = v) } }
            if (l.kind == LayerKind.VIDEO && l.sourceId == SourceIds.GAME) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Box follows the game's shape", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(l.matchShape, { v -> set { it.copy(matchShape = v) } })
                }
                OutlinedButton(onClick = { studio.matchGameShape(l.id) }) { Text("Match game shape now") }
            }
            if (l.fit == FitMode.FIT && l.kind == LayerKind.VIDEO) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Blurred picture in the empty space", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Switch(l.blurBars, { v -> set { it.copy(blurBars = v) } })
            }
            if (l.kind == LayerKind.VIDEO && l.sourceId == SourceIds.GAME) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Remove black borders automatically", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Switch(l.autoTrim, { v -> set { it.copy(autoTrim = v) } })
            }
            if (l.kind == LayerKind.IMAGE) {
                val format by studio.format.collectAsState()
                val (w, h) = Presets.pixelSize(l.box, format)
                val (w1080, h1080) = Presets.pixelSize(l.box, format.copy(resolution = Resolution.FHD_1080))
                Text("Best image size for this box: $w1080 × $h1080 px (1080p) or $w × $h px at ${format.resolution.label}. " +
                    "Other sizes are fitted inside the box without stretching.", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(onClick = { set { it.copy(box = NRect.FULL, fit = FitMode.FILL) } }) { Text("Fill the whole canvas") }
        }
        if (l.kind == LayerKind.VIDEO && l.sourceId == SourceIds.FACECAM) {
            FrameControls(l, studio, { shape -> set { it.copy(shape = shape) } }, { box -> set { it.copy(box = box) } }) { f -> set { it.copy(frame = f) } }
            BeautyControls(l, studio) { b -> set { it.copy(beauty = b) } }
        }
        if (l.kind == LayerKind.VIDEO && l.sourceId == SourceIds.FACECAM) FilterControls(l) { f -> set { it.copy(filter = f) } }
        if (l.kind == LayerKind.VIDEO || l.kind == LayerKind.IMAGE) {
            SliderRow("Zoom", l.zoom, 1f..8f) { v -> set { it.copy(zoom = v) } }
            SliderRow("Move picture left/right", l.panX, -1f..1f) { v -> set { it.copy(panX = v) } }
            SliderRow("Move picture up/down", l.panY, -1f..1f) { v -> set { it.copy(panY = v) } }
            Label("Crop edges")
            SliderRow("Left", l.crop.left, 0f..0.45f) { v -> set { it.copy(crop = it.crop.copy(left = v)) } }
            SliderRow("Right", 1f - l.crop.right, 0f..0.45f) { v -> set { it.copy(crop = it.crop.copy(right = 1f - v)) } }
            SliderRow("Top", l.crop.top, 0f..0.45f) { v -> set { it.copy(crop = it.crop.copy(top = v)) } }
            SliderRow("Bottom", 1f - l.crop.bottom, 0f..0.45f) { v -> set { it.copy(crop = it.crop.copy(bottom = 1f - v)) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    if (l.sourceId == SourceIds.FACECAM) studio.setFacecamTurn((l.rotation + 90) % 360)
                    else set { it.copy(rotation = (it.rotation + 90) % 360) }
                }) { Text("Rotate ${l.rotation}°") }
                FilterChip(l.mirror, { set { it.copy(mirror = !it.mirror) } }, label = { Text("Mirror") })
            }
            Label("Shape")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Shape.entries.forEach { s -> FilterChip(l.shape == s, { set { it.copy(shape = s) } }, label = { Text(s.name.lowercase().replaceFirstChar(Char::uppercase)) }) }
            }
            if (l.sourceId == SourceIds.FACECAM) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Border", modifier = Modifier.weight(1f))
                    Switch(l.borderWidth > 0f, { on -> set { it.copy(borderWidth = if (on) 6f else 0f) } })
                }
                if (l.borderWidth > 0f) {
                    SliderRow("Thickness", l.borderWidth, 1f..24f) { v -> set { it.copy(borderWidth = v) } }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        borderColors.forEach { (name, argb) ->
                            FilterChip(l.borderColor == argb, { set { it.copy(borderColor = argb) } }, label = { Text(name) })
                        }
                    }
                }
            } else SliderRow("Border", l.borderWidth, 0f..16f) { v -> set { it.copy(borderWidth = v) } }
        }
        SliderRow("Opacity", l.opacity, 0f..1f) { v -> set { it.copy(opacity = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { studio.setScene(studio.scene.value.moveUp(l.id)) }) { Text("Bring forward") }
            OutlinedButton(onClick = { studio.setScene(studio.scene.value.moveDown(l.id)) }) { Text("Send back") }
            if (l.kind != LayerKind.VIDEO) TextButton(onClick = { studio.removeLayer(l.id); onRemoved() }) { Text("Remove") }
        }
    }
}

private val borderColors = listOf(
    "White" to 0xFFFFFFFF.toInt(), "Red" to 0xFFFF4D5A.toInt(), "Yellow" to 0xFFFFC83D.toInt(),
    "Green" to 0xFF3DD68C.toInt(), "Blue" to 0xFF3D8BFF.toInt(), "Purple" to 0xFFA35CFF.toInt(),
    "Pink" to 0xFFFF5CC8.toInt(), "Black" to 0xFF000000.toInt(),
)

@Composable
private fun FrameControls(l: Layer, studio: Studio, onShape: (Shape) -> Unit, onBox: (NRect) -> Unit, onChange: (FacecamFrame) -> Unit) {
    val f = l.frame
    val hasOwn by studio.facecamFrame.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { if (studio.setFacecamFrame(it)) onChange(l.frame.copy(style = FrameStyle.CUSTOM)) }
    }
    val fmt by studio.format.collectAsState()
    // a frame that shines outside the facecam needs a little room, so nothing of it is cut off
    fun choose(n: FacecamFrame) { onChange(n); if (n.style.wide && n.style != f.style && !l.locked) onBox(n.movedIn(l.box, fmt.width, fmt.height)) }
    Label("Facecam frame")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // the newest first, right after "None"
        FrameStyle.entries.sortedBy { if (it == FrameStyle.NONE) 0 else if (it.wide) 1 else if (it == FrameStyle.CUSTOM) 3 else 2 }.forEach { s ->
            FilterChip(f.style == s, {
                if (s == FrameStyle.CUSTOM && !hasOwn) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                else FrameLook.all.firstOrNull { it.style == s }.let { first -> choose(if (first != null && !f.style.raced) first.on(f) else f.copy(style = s)) }
            }, label = { Text(s.label) })
        }
    }
    if (f.style == FrameStyle.CUSTOM) {
        OutlinedButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Choose another PNG") }
        Text("Use a PNG with a see-through middle, in about the same shape as your facecam.", style = MaterialTheme.typography.bodySmall)
    } else if (f.style == FrameStyle.NEPAL || f.style == FrameStyle.DRAGON) SliderRow("Frame size", f.size.coerceIn(0.6f, 1.5f), 0.6f..1.5f) { onChange(f.copy(size = it)) }
    else if (f.style != FrameStyle.NONE) SliderRow("Frame thickness", f.size, 0.4f..2.5f) { onChange(f.copy(size = it)) }
    if (f.style.tinted) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        frameColors.forEach { (name, argb) -> FilterChip(f.color == argb, { onChange(f.copy(color = argb)) }, label = { Text(name) }) }
    }
    if (f.style.raced) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrameLook.all.filter { it.style == f.style }.forEach { look ->
                FilterChip(look.isOn(f), { FrameLook.shape(look, l.shape).let { if (it != l.shape) onShape(it) }; onChange(look.on(f)) }, label = { Text(look.label) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Rainbow colours", modifier = Modifier.weight(1f))
            Switch(f.rainbow, { onChange(f.copy(rainbow = it)) })
        }
        if (!f.rainbow) {
            ColourRow("First colour", f.color) { onChange(f.copy(color = it)) }
            ColourRow("Second colour", f.color2) { onChange(f.copy(color2 = it)) }
        }
        if (l.shape != Shape.CIRCLE) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrameCorners.entries.forEach { c -> FilterChip(f.corners == c, { onChange(f.copy(corners = c)) }, label = { Text(c.label) }) }
        }
    }
    if (f.style.raced || f.style == FrameStyle.NEPAL) Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (f.style == FrameStyle.ENERGY) "Flying sparks" else "Moving dots", modifier = Modifier.weight(1f))
        Switch(f.dots, { onChange(f.copy(dots = it)) })
    }
    if (f.style.wide) {
        OutlinedButton(onClick = { onBox(f.movedIn(l.box, fmt.width, fmt.height)) }) { Text("Move in from the edge") }
        Text("Use this when part of the frame is cut off at the side of the screen.", style = MaterialTheme.typography.bodySmall)
    }
    if (f.style.moves) Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Moving frame", modifier = Modifier.weight(1f))
        Switch(f.animated, { onChange(f.copy(animated = it)) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Name tag", modifier = Modifier.weight(1f))
        Switch(f.tagOn, { onChange(f.copy(tagOn = it)) })
    }
    if (f.tagOn) OutlinedTextField(f.tag, { onChange(f.copy(tag = it.replace('\n', ' ').take(30))) }, singleLine = true,
        label = { Text("Name on the tag") }, modifier = Modifier.fillMaxWidth())
}

/** Any colour: a strip for the hue, shown in the colour itself. */
@Composable
private fun ColourRow(label: String, value: Int, onChange: (Int) -> Unit) {
    val hsv = FloatArray(3).also { android.graphics.Color.colorToHSV(value, it) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(110.dp))
        androidx.compose.foundation.layout.Box(Modifier.width(26.dp).height(26.dp).background(androidx.compose.ui.graphics.Color(value), androidx.compose.foundation.shape.CircleShape))
        Slider(hsv[0], { onChange(android.graphics.Color.HSVToColor(floatArrayOf(it, 0.92f, 1f))) }, valueRange = 0f..359f, modifier = Modifier.weight(1f).padding(start = 8.dp))
    }
}

private val frameColors = listOf("Cyan" to 0xFF25D9FF.toInt()) + borderColors

@Composable
private fun BeautyControls(l: Layer, studio: Studio, onChange: (Beauty) -> Unit) {
    val b = l.beauty
    Label("Face beauty")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Beauty.presets.forEach { (name, p) -> FilterChip(b == p, { onChange(p) }, label = { Text(name) }) }
    }
    if (b.isNone && studio.beautyStopped) Text("Face beauty closed the app last time, so it was turned off. If that happens again, this phone can't run it. " +
        "The facecam filters below still work.", style = MaterialTheme.typography.bodySmall)
    if (!b.isNone) {
        var note by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { while (true) { note = studio.beautyNote(); delay(1000) } }
        if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
    }
    SliderRow("Smooth face", b.smooth, 0f..1f) { onChange(b.copy(smooth = it)) }
    SliderRow("Younger", b.young, 0f..1f) { onChange(b.copy(young = it)) }
    SliderRow("Glow", b.glow, 0f..1f) { onChange(b.copy(glow = it)) }
    SliderRow("Bright eyes", b.eyes, 0f..1f) { onChange(b.copy(eyes = it)) }
    SliderRow("Whiter teeth", b.teeth, 0f..1f) { onChange(b.copy(teeth = it)) }
    SliderRow("Slim face", b.slim, 0f..1f) { onChange(b.copy(slim = it)) }
    SliderRow("Jaw", b.jaw, 0f..1f) { onChange(b.copy(jaw = it)) }
    SliderRow("Bigger eyes", b.bigEyes, 0f..1f) { onChange(b.copy(bigEyes = it)) }
}

@Composable
private fun FilterControls(l: Layer, onChange: (VideoFilter) -> Unit) {
    val f = l.filter
    Label("Facecam filters")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VideoFilter.presets.forEach { (name, p) -> FilterChip(f == p, { onChange(p) }, label = { Text(name) }) }
    }
    SliderRow("Smooth skin", f.smooth, 0f..1f) { onChange(f.copy(smooth = it)) }
    SliderRow("Brightness", f.brightness, -1f..1f) { onChange(f.copy(brightness = it)) }
    SliderRow("Contrast", f.contrast, -1f..1f) { onChange(f.copy(contrast = it)) }
    SliderRow("Colour", f.saturation, -1f..1f) { onChange(f.copy(saturation = it)) }
    SliderRow("Warmth", f.warmth, -1f..1f) { onChange(f.copy(warmth = it)) }
}

@Composable
private fun TextDialog(onDone: (String) -> Unit, onCancel: () -> Unit) {
    var t by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onCancel, confirmButton = { TextButton({ onDone(t) }) { Text("Add") } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } }, title = { Text("Text overlay") },
        text = { OutlinedTextField(t, { t = it }, singleLine = true, placeholder = { Text("e.g. Rank push tonight!") }) })
}

// ---------------------------------------------------------------- Audio

@Composable
fun AudioPanel(studio: Studio) {
    val channels by studio.mixer.channels.collectAsState()
    val speaker by studio.speakerMode.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SoundCheckRow(studio)
        channels.forEach { c ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.label, modifier = Modifier.weight(1f))
                    Text(if (c.muted) "Muted" else "${(c.gain * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.width(8.dp))
                    Switch(!c.muted, { on -> studio.mixer.setMuted(c.id, !on) })
                }
                androidx.compose.material3.LinearProgressIndicator(progress = { c.level.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Slider(c.gain, { v -> studio.mixer.setGain(c.id, v) }, valueRange = 0f..2f)
            }
        }
        if (channels.isEmpty()) Text("Audio starts with the studio.", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Speaker mode", modifier = Modifier.weight(1f))
            Switch(speaker, { studio.setSpeakerMode(it) })
        }
        Text("Works with every game and brings your teammates' voices too. Play the game out loud, put this phone close to it, and the mic picks up " +
            "the game, your team and you. The game sound sent over Wi-Fi is muted meanwhile. Turn this off when you use earphones on the game phone.",
            style = MaterialTheme.typography.bodySmall)
    }
}

/** Says whether the game's sound really arrives and, if not, what to do. */
@Composable
private fun SoundCheckRow(studio: Studio) {
    var check by remember { mutableStateOf(studio.soundCheck()) }
    LaunchedEffect(Unit) { while (true) { check = studio.soundCheck(); delay(300) } }
    val c = check ?: return
    Text((if (c.ok == true) "✓ " else if (c.ok == false) "! " else "") + c.text, style = MaterialTheme.typography.bodyMedium,
        color = when (c.ok) { true -> androidx.compose.ui.graphics.Color(0xFF3DD68C); false -> androidx.compose.ui.graphics.Color(0xFFFFB547); null -> MaterialTheme.colorScheme.onSurfaceVariant })
}

// ---------------------------------------------------------------- Layouts

@Composable
fun LayoutsPanel(studio: Studio) {
    val saved by studio.savedLayouts.collectAsState()
    val format by studio.format.collectAsState()
    var name by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label("Canvas")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Orientation.entries.forEach { o -> FilterChip(format.orientation == o, { studio.setOrientation(o) }, label = { Text(if (o == Orientation.LANDSCAPE) "16:9" else "9:16") }) }
            Resolution.entries.forEach { r -> FilterChip(format.resolution == r, { studio.setFormat(format.copy(resolution = r)) }, label = { Text(r.label) }) }
            listOf(30, 60).forEach { f -> FilterChip(format.fps == f, { studio.setFormat(format.copy(fps = f)) }, label = { Text("$f fps") }) }
        }
        val scene by studio.scene.collectAsState()
        if (Presets.hasSplit(scene)) {
            Label("Game and facecam split")
            val split = Presets.splitOf(scene)
            SliderRow("Game ${Math.round(split * 100)}% / Cam ${100 - Math.round(split * 100)}%", split, 0.2f..0.8f) { studio.setSplit(it) }
        }
        Label("Ready-made layouts")
        (Presets.all + saved).filter { it.orientation == format.orientation }.forEach { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { studio.setScene(s) }, modifier = Modifier.weight(1f)) { Text(s.name) }
                if (s.id.startsWith("saved-")) TextButton(onClick = { studio.deleteLayout(s.id) }) { Text("Delete") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Save this layout as") }, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Button(onClick = { studio.saveLayout(name.ifBlank { "My layout" }); name = "" }) { Text("Save") }
        }
    }
}

// ---------------------------------------------------------------- shared bits

@Composable
fun Label(t: String) = Text(t, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(150.dp))
        Slider(value, onChange, valueRange = range, modifier = Modifier.weight(1f))
    }
}

@Composable
fun SecretField(value: String, label: String, onChange: (String) -> Unit) =
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
