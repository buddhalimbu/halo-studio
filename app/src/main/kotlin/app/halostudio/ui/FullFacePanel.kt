package app.halostudio.ui

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import app.halostudio.Studio
import app.halostudio.core.BannerMove
import app.halostudio.core.ClothLine
import app.halostudio.core.FaceFormat
import app.halostudio.core.FullLook
import app.halostudio.core.FullStyle
import kotlinx.coroutines.delay

/** What is left of the full facecam, "0:23", or null without an end. */
@Composable
private fun timeLeft(full: Studio.FullNow): String? {
    val end = full.endsAt ?: return null
    var now by remember { mutableStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(end) { while (true) { now = SystemClock.uptimeMillis(); delay(200) } }
    val s = ((end - now + 999) / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/** Next to Exit on every tab while the facecam is big. Viewers don't see it. */
@Composable
fun FullBackButton(studio: Studio) {
    val full by studio.full.collectAsState()
    full?.let { f -> TextButton(onClick = { studio.hideFull() }) { Text("Back to corner" + (timeLeft(f)?.let { " $it" } ?: "")) } }
}

@Composable
fun FullFaceControls(studio: Studio) {
    val full by studio.full.collectAsState()
    val f by studio.fullSettings.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label("Full facecam")
        full?.let { now ->
            val left = timeLeft(now)
            Text(if (left != null) "Back to your corner in" else "Stays until you tap", style = MaterialTheme.typography.bodySmall)
            if (left != null) Text(left, style = MaterialTheme.typography.displaySmall)
            Button(onClick = { studio.hideFull() }, modifier = Modifier.fillMaxWidth()) { Text("Back to corner now") }
            if (left != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { studio.moreFull(30) }) { Text("+ 30 seconds") }
                OutlinedButton(onClick = { studio.keepFull() }) { Text("Stay until I tap") }
            }
            LookControls(studio, f)
            Text("Your layout isn't changed: the facecam goes back to the same place and size.", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FullStyle.entries.forEach { s -> FilterChip(f.style == s, { studio.setFull(f.copy(style = s)) }, label = { Text(s.label) }) }
        }
        LookControls(studio, f)
        SliderRow("How long: " + words(f.seconds), f.seconds.toFloat(), 5f..300f) { v -> studio.setFull(f.copy(seconds = Math.round(v / 5f) * 5)) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(10, 30, 60, 120).forEach { s -> FilterChip(f.seconds == s, { studio.setFull(f.copy(seconds = s)) }, label = { Text(words(s)) }) }
        }
        SwitchRow("Start live or recording with it", f.onLive) { studio.setFull(f.copy(onLive = it)) }
        SwitchRow("Go back when the game phone turns sideways", f.untilGame) { studio.setFull(f.copy(untilGame = it)) }
        Text("Banner while it is full", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BannerMove.entries.forEach { b -> FilterChip(f.bar == b, { studio.setFull(f.copy(bar = b)) }, label = { Text(b.label) }) }
        }
        Text(if (f.bar == BannerMove.TOP) "The banner stays where it is." else "The banner hides, and comes back when the facecam goes to its corner.", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { studio.showFull() }, modifier = Modifier.fillMaxWidth()) { Text("Show full facecam now") }
        Text("Your layout isn't changed. For the best picture, stand this phone sideways.", style = MaterialTheme.typography.bodySmall)
    }
}

/** Cuts the person out of a green cloth, in the corner and in the full facecam. */
@Composable
fun GreenClothControls(studio: Studio) {
    val c by studio.cloth.collectAsState()
    val note by studio.clothNote.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label("Green cloth")
        SwitchRow("Remove green cloth", c.on) { studio.setCloth(c.copy(on = it)) }
        if (!c.on) {
            Text("With a green cloth behind you, viewers see only you in front of the game.", style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Text("Line around me", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ClothLine.entries.forEach { l -> FilterChip(c.line == l, { studio.setCloth(c.copy(line = l)) }, label = { Text(l.label) }) }
        }
        SliderRow("Remove more green: ${Math.round(c.more * 100)}%", c.more, 0f..1f) { studio.setCloth(c.copy(more = it)) }
        SliderRow("Soft edges: ${Math.round(c.soft * 100)}%", c.soft, 0f..1f) { studio.setCloth(c.copy(soft = it)) }
        OutlinedButton(onClick = { studio.findCloth() }, modifier = Modifier.fillMaxWidth()) { Text("Pick the cloth colour from my camera") }
        Text("Your frame and corners are hidden while this is on. Turn it off and they are back as before.", style = MaterialTheme.typography.bodySmall)
    }
}

/** Format, gaps and place of the big facecam. They work while it is open too. */
@Composable
private fun LookControls(studio: Studio, f: Studio.FullSettings) {
    val k = f.look
    fun set(l: FullLook) = studio.setFull(f.copy(look = l))
    Text("Format", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FaceFormat.entries.forEach { a -> FilterChip(k.format == a, { set(k.copy(format = a)) }, label = { Text(a.label) }) }
    }
    if (f.style == FullStyle.SCREEN) SliderRow("Fill: " + if (k.fill >= 0.995f) "no gaps" else "${Math.round(k.fill * 100)}%", k.fill, 0f..1f) { set(k.copy(fill = it)) }
    SliderRow("Move up/down", k.move, -1f..1f) { set(k.copy(move = if (it > -0.04f && it < 0.04f) 0f else it)) }
}

private fun words(s: Int) = when { s < 60 -> "$s s"; s % 60 == 0 -> "${s / 60} min"; else -> "${s / 60} min ${s % 60} s" }

@Composable
private fun SwitchRow(t: String, on: Boolean, change: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(t, modifier = Modifier.weight(1f)); Switch(on, change)
}
