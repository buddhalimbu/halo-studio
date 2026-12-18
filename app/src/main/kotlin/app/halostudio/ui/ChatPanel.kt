package app.halostudio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.halostudio.Studio

/** Viewer chat from YouTube and Facebook, read here and optionally shown on the stream. */
@Composable
fun ChatPanel(studio: Studio) {
    val chat = studio.chat
    val settings by chat.settings.collectAsState()
    val running by chat.running.collectAsState()
    val status by chat.status.collectAsState()
    val messages by chat.messages.collectAsState()
    val overlay by studio.chatOverlay.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label("Viewer chat")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Show chat on the stream", modifier = Modifier.weight(1f))
            Switch(overlay, { studio.setChatOverlay(it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Read new messages aloud", modifier = Modifier.weight(1f))
            Switch(settings.readAloud, { chat.update(settings.copy(readAloud = it)) })
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("YouTube", fontWeight = FontWeight.SemiBold)
                SecretField(settings.youtubeKey, "YouTube API key") { chat.update(settings.copy(youtubeKey = it.trim())) }
                OutlinedTextField(settings.youtubeTarget, { chat.update(settings.copy(youtubeTarget = it.trim())) }, singleLine = true,
                    label = { Text("Live video link, or your channel @handle") }, modifier = Modifier.fillMaxWidth())
                Text("Create a free API key in Google Cloud: turn on \"YouTube Data API v3\" and make an API key. " +
                    "With your channel @handle, the app finds your current live stream by itself.",
                    style = MaterialTheme.typography.bodySmall)
                PlatformRow("YouTube", running, status, onStart = chat::startYouTube, onStop = chat::stopYouTube)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Facebook", fontWeight = FontWeight.SemiBold)
                SecretField(settings.facebookToken, "Facebook access token") { chat.update(settings.copy(facebookToken = it.trim())) }
                OutlinedTextField(settings.facebookVideo, { chat.update(settings.copy(facebookVideo = it.trim())) }, singleLine = true,
                    label = { Text("Live video ID (optional)") }, modifier = Modifier.fillMaxWidth())
                Text("Make a Page access token in Meta's Graph API Explorer with permission to read your page's live videos and comments. " +
                    "Leave the video ID empty and the app finds the live video by itself.",
                    style = MaterialTheme.typography.bodySmall)
                PlatformRow("Facebook", running, status, onStart = chat::startFacebook, onStop = chat::stopFacebook)
            }
        }
        Text("TikTok doesn't offer a public way for apps to read live comments, so TikTok chat can't be shown here. " +
            "Keep TikTok Live Studio or the TikTok app open on another phone for that.",
            style = MaterialTheme.typography.bodySmall)

        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Messages")
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            if (messages.isNotEmpty()) TextButton(onClick = chat::clear) { Text("Clear") }
        }
        if (messages.isEmpty()) Text("New messages show here once chat reading is on.", style = MaterialTheme.typography.bodySmall)
        messages.takeLast(60).asReversed().forEach { m ->
            Row {
                Text("${m.author}: ", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium,
                    color = if (m.platform == "YouTube") LiveRed else MaterialTheme.colorScheme.primary)
                Text(m.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun PlatformRow(name: String, running: Set<String>, status: Map<String, String>, onStart: () -> Unit, onStop: () -> Unit) {
    val on = name in running
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (on) OutlinedButton(onClick = onStop) { Text("Stop reading") } else Button(onClick = onStart) { Text("Read chat") }
        Text(status[name].orEmpty().ifEmpty { if (on) "Starting" else "Off" }, style = MaterialTheme.typography.bodySmall)
    }
}
