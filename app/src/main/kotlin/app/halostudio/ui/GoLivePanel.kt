package app.halostudio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.dp
import app.halostudio.Studio
import app.halostudio.streaming.RtmpOutput

@Composable
fun GoLivePanel(studio: Studio) {
    val dests by studio.destinations.collectAsState()
    val state by studio.engine.state.collectAsState()
    val format by studio.format.collectAsState()
    var record by remember { mutableStateOf(false) }
    var bitrateMbps by remember { mutableStateOf(if (format.resolution.shortSide >= 1080) 6f else 4f) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(0) }
    val running = remember(state, busy) { studio.engine.isRunning }
    val cover by studio.cover.collectAsState()
    var elapsed by remember { mutableStateOf(0L) }
    LaunchedEffect(running) {
        while (running) {
            elapsed = (System.currentTimeMillis() - studio.engine.startedAtMs).coerceAtLeast(0L)
            delay(1000)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        dests.forEachIndexed { i, d ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(d.platform.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        val st = state.outputs.firstOrNull { it.first.platform == d.platform }?.second
                        if (st != null) Text(phaseWord(st.phase), color = if (st.phase == RtmpOutput.Phase.LIVE) OkGreen else WarnAmber,
                            style = MaterialTheme.typography.labelMedium)
                        Switch(d.enabled, { on -> studio.setDestinations(dests.toMutableList().also { it[i] = d.copy(enabled = on) }) }, enabled = !running)
                    }
                    if (d.enabled) {
                        OutlinedTextField(d.server, { v -> studio.setDestinations(dests.toMutableList().also { it[i] = d.copy(server = v) }) },
                            label = { Text("Server URL") }, singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth())
                        SecretField(d.streamKey, "Stream key") { v -> if (!running) studio.setDestinations(dests.toMutableList().also { it[i] = d.copy(streamKey = v) }) }
                        Text(d.platform.keyHelp, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        state.outputs.firstOrNull { it.first.platform == d.platform }?.second?.message?.takeIf { it.isNotEmpty() }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        SliderRow("Video bitrate ${"%.1f".format(bitrateMbps)} Mbps", bitrateMbps, 1.5f..9f) { bitrateMbps = it }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Also record an MP4 on this phone", modifier = Modifier.weight(1f))
            Switch(record, { record = it }, enabled = !running)
        }
        if (error.isNotEmpty()) Text(error, color = LiveRed, style = MaterialTheme.typography.bodySmall)
        if (!running) Button(onClick = {
            error = studio.goLive((bitrateMbps * 1_000_000).toInt(), record) ?: ""
            busy++
        }, modifier = Modifier.fillMaxWidth()) { Text("Go live") }
        else Button(onClick = { studio.stopLive(); busy++ }, colors = ButtonDefaults.buttonColors(containerColor = LiveRed), modifier = Modifier.fillMaxWidth()) {
            Text((if (state.live) "End stream" else "Stop recording") + "  ${clock(elapsed)}  ${state.videoKbps} kbps")
        }
        if (running) {
            val stats by studio.compositor.stats.collectAsState()
            Text(if (stats.droppedFrames == 0L) "Smooth: no frames skipped"
                 else "${stats.droppedFrames} frames skipped because the phone was busy. Try 720p or 30 fps if this keeps growing.",
                color = if (stats.droppedFrames == 0L) OkGreen else WarnAmber, style = MaterialTheme.typography.bodySmall)
        }
        if (!running && studio.lastRecording.isNotEmpty())
            Text("Last recording saved to ${studio.lastRecording}", style = MaterialTheme.typography.bodySmall)
        if (!running) OutlinedButton(onClick = {
            error = studio.goLive((bitrateMbps * 1_000_000).toInt(), record = true, recordOnly = true) ?: ""
            busy++
        }, modifier = Modifier.fillMaxWidth()) { Text("Record only (no live)") }
        Label("Break screens")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Studio.Cover.entries.forEach { c ->
                FilterChip(cover == c, { studio.setCover(if (cover == c) null else c) }, label = { Text(c.text) })
            }
        }
        Text(if (cover != null) "Viewers see \"${cover!!.text}\" and hear nothing. Tap it again to come back."
             else "Covers the whole stream and mutes the mic and game sound, for breaks or when you type a password.",
            style = MaterialTheme.typography.bodySmall)
    }
}

private fun clock(ms: Long): String {
    val t = ms / 1000
    return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
}

private fun phaseWord(p: RtmpOutput.Phase) = when (p) {
    RtmpOutput.Phase.IDLE -> ""
    RtmpOutput.Phase.CONNECTING -> "Connecting"
    RtmpOutput.Phase.LIVE -> "Live"
    RtmpOutput.Phase.RETRYING -> "Reconnecting"
    RtmpOutput.Phase.FAILED -> "Failed"
    RtmpOutput.Phase.STOPPED -> "Stopped"
}

