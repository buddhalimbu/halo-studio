package app.halostudio.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import app.halostudio.core.FitMode
import app.halostudio.core.Layer
import app.halostudio.core.LayerKind
import app.halostudio.core.NRect
import app.halostudio.core.Orientation
import app.halostudio.core.Presets
import app.halostudio.core.Resolution
import app.halostudio.core.Shape

// ---------------------------------------------------------------- Sources

@Composable
fun SourcesPanel(studio: Studio, onRequestScreenCapture: () -> Unit) {
    val game by studio.gameInput.collectAsState()
    val airplay by studio.airplay.status.collectAsState()
    val hdmi by studio.hdmi.status.collectAsState()
    val screen by studio.screen.status.collectAsState()
    val face by studio.facecam.status.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Game screen input", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Studio.GameInput.entries.forEach { g ->
                FilterChip(selected = game == g, onClick = { studio.selectGame(g) }, label = { Text(g.label) })
            }
        }
        when (game) {
            Studio.GameInput.AIRPLAY -> SourceStatusCard("iPhone screen mirroring", airplay, onReconnect = studio::reconnectGame)
            Studio.GameInput.HDMI -> SourceStatusCard("HDMI capture card", hdmi, onReconnect = studio::reconnectGame)
            Studio.GameInput.SCREEN -> SourceStatusCard("This phone's screen", screen,
                onReconnect = { if (studio.screen.needsPermission) onRequestScreenCapture() else studio.reconnectGame() },
                extraAction = { if (studio.screen.needsPermission) Button(onClick = onRequestScreenCapture) { Text("Allow capture") } })
            Studio.GameInput.NONE -> Text("No game input. Pick one above.", style = MaterialTheme.typography.bodySmall)
        }
        SourceStatusCard("Front camera", face, onReconnect = studio.facecam::restart)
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
            OutlinedButton(onClick = { set { it.copy(box = NRect.FULL, fit = FitMode.FILL) } }) { Text("Fill the whole canvas") }
        }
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
                OutlinedButton(onClick = { set { it.copy(rotation = (it.rotation + 90) % 360) } }) { Text("Rotate ${l.rotation}°") }
                FilterChip(l.mirror, { set { it.copy(mirror = !it.mirror) } }, label = { Text("Mirror") })
            }
            Label("Shape")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Shape.entries.forEach { s -> FilterChip(l.shape == s, { set { it.copy(shape = s) } }, label = { Text(s.name.lowercase().replaceFirstChar(Char::uppercase)) }) }
            }
            SliderRow("Border", l.borderWidth, 0f..16f) { v -> set { it.copy(borderWidth = v) } }
        }
        SliderRow("Opacity", l.opacity, 0f..1f) { v -> set { it.copy(opacity = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { studio.setScene(studio.scene.value.moveUp(l.id)) }) { Text("Bring forward") }
            OutlinedButton(onClick = { studio.setScene(studio.scene.value.moveDown(l.id)) }) { Text("Send back") }
            if (l.kind != LayerKind.VIDEO) TextButton(onClick = { studio.removeLayer(l.id); onRemoved() }) { Text("Remove") }
        }
    }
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
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
    }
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
            Orientation.entries.forEach { o -> FilterChip(format.orientation == o, { studio.setFormat(format.copy(orientation = o)) }, label = { Text(if (o == Orientation.LANDSCAPE) "16:9" else "9:16") }) }
            Resolution.entries.forEach { r -> FilterChip(format.resolution == r, { studio.setFormat(format.copy(resolution = r)) }, label = { Text(r.label) }) }
            listOf(30, 60).forEach { f -> FilterChip(format.fps == f, { studio.setFormat(format.copy(fps = f)) }, label = { Text("$f fps") }) }
        }
        Label("Ready-made layouts")
        (Presets.all + saved).forEach { s ->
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
