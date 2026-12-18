package app.halostudio.ui

import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.halostudio.Studio
import app.halostudio.streaming.RtmpOutput

@Composable
fun GoLivePanel(studio: Studio) {
    val ctx = LocalContext.current
    val dests by studio.destinations.collectAsState()
    val state by studio.engine.state.collectAsState()
    val format by studio.format.collectAsState()
    var record by remember { mutableStateOf(false) }
    var bitrateMbps by remember { mutableStateOf(if (format.resolution.shortSide >= 1080) 6f else 4f) }
    var error by remember { mutableStateOf("") }
    val running = studio.engine.isRunning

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
            val pfd = if (record) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, "HaloStudio_${System.currentTimeMillis()}.mp4")
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Halo Studio")
                }
                ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)?.let { ctx.contentResolver.openFileDescriptor(it, "rw") }
            } else null
            error = studio.goLive((bitrateMbps * 1_000_000).toInt(), pfd) ?: ""
            if (error.isNotEmpty()) pfd?.close()
        }, modifier = Modifier.fillMaxWidth()) { Text(if (dests.any { it.enabled }) "Go live" else "Start recording") }
        else Button(onClick = { studio.stopLive() }, colors = ButtonDefaults.buttonColors(containerColor = LiveRed), modifier = Modifier.fillMaxWidth()) {
            Text("End stream (${state.videoKbps} kbps)")
        }
    }
}

private fun phaseWord(p: RtmpOutput.Phase) = when (p) {
    RtmpOutput.Phase.IDLE -> ""
    RtmpOutput.Phase.CONNECTING -> "Connecting"
    RtmpOutput.Phase.LIVE -> "Live"
    RtmpOutput.Phase.RETRYING -> "Reconnecting"
    RtmpOutput.Phase.FAILED -> "Failed"
    RtmpOutput.Phase.STOPPED -> "Stopped"
}

