package app.halostudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.halostudio.core.AudioState
import app.halostudio.core.ConnectionState
import app.halostudio.core.SourceStatus

/**
 * One input's live status: connection, received resolution, frames per second, audio and a
 * Reconnect button. Used for the iPhone (AirPlay), the HDMI card, the screen and the facecam.
 */
@Composable
fun SourceStatusCard(
    title: String,
    status: SourceStatus,
    onReconnect: (() -> Unit)?,
    modifier: Modifier = Modifier,
    extraAction: (@Composable () -> Unit)? = null,
) {
    val (dot, word) = when (status.state) {
        ConnectionState.CONNECTED -> OkGreen to "Connected"
        ConnectionState.CONNECTING -> WarnAmber to "Connecting"
        ConnectionState.WAITING -> WarnAmber to "Waiting"
        ConnectionState.ERROR -> LiveRed to "Problem"
        ConnectionState.OFF -> Color.Gray to "Off"
    }
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(dot, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(word, style = MaterialTheme.typography.labelMedium, color = dot)
            }
            Spacer(Modifier.padding(top = 10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Stat("Resolution", if (status.width > 0) "${status.width}×${status.height}" else "–")
                Stat("FPS", if (status.state == ConnectionState.CONNECTED) "%.0f".format(status.fps) else "–")
                Stat("Audio", audioWord(status.audio))
                Stat("Video", status.codec.ifEmpty { "–" }.take(14))
            }
            if (status.message.isNotEmpty()) {
                Spacer(Modifier.padding(top = 8.dp))
                Text(status.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onReconnect != null || extraAction != null) {
                Spacer(Modifier.padding(top = 10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onReconnect != null) FilledTonalButton(onClick = onReconnect) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Reconnect")
                    }
                    extraAction?.invoke()
                }
            }
        }
    }
}

private fun audioWord(a: AudioState) = when (a) {
    AudioState.RECEIVING -> "Receiving"
    AudioState.WAITING -> "Waiting"
    AudioState.MUTED -> "Muted"
    AudioState.UNSUPPORTED -> "Separate"
    AudioState.NONE -> "–"
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}
