package app.halostudio.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import app.halostudio.Studio

private val tabs = listOf("Sources", "Layer", "Audio", "Go live", "Chat", "Layouts", "About")

@Composable
fun StudioScreen(studio: Studio, onRequestScreenCapture: () -> Unit, onRetryPermissions: () -> Unit, onExit: () -> Unit = {}) {
    var askExit by remember { mutableStateOf(false) }
    if (askExit) androidx.compose.material3.AlertDialog(
        onDismissRequest = { askExit = false },
        title = { Text("Exit Sajilo Live?") },
        text = { Text("Your stream or recording will stop, and the camera, mic and mirroring will turn off.") },
        confirmButton = { androidx.compose.material3.TextButton({ askExit = false; onExit() }) { Text("Stop and exit") } },
        dismissButton = { androidx.compose.material3.TextButton({ askExit = false }) { Text("Keep going") } },
    )
    val scene by studio.scene.collectAsState()
    val format by studio.format.collectAsState()
    val live by studio.engine.state.collectAsState()
    var selected by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableIntStateOf(0) }
    val wide = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val preview: @Composable (Modifier) -> Unit = { m ->
            Column(m, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (live.live || live.recording) Text(if (live.live) "● LIVE" else "● REC", color = LiveRed, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(4.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    FullBackButton(studio)
                    androidx.compose.material3.TextButton(onClick = { if (studio.isBroadcasting) askExit = true else onExit() }) { Text("Exit") }
                }
                val full by studio.full.collectAsState()
                PreviewEditor(studio.compositor, format, scene, selected,
                    onSelect = { selected = it; if (it != null) tab = 1 },
                    onBoxChange = { id, box -> studio.updateLayer(id) { it.copy(box = box) } },
                    editing = full == null)
            }
        }
        val controls: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                PrimaryScrollableTabRow(selectedTabIndex = tab) {
                    tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
                }
                Box(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                    when (tab) {
                        0 -> SourcesPanel(studio, onRequestScreenCapture)
                        1 -> LayerPanel(studio, selected) { selected = it }
                        2 -> AudioPanel(studio)
                        3 -> GoLivePanel(studio)
                        4 -> ChatPanel(studio)
                        5 -> LayoutsPanel(studio)
                        else -> AboutPanel()
                    }
                }
            }
        }
        if (wide) Row(Modifier.safeDrawingPadding()) {
            preview(Modifier.weight(1.4f).padding(8.dp))
            controls(Modifier.weight(1f).widthIn(min = 320.dp))
        } else Column(Modifier.safeDrawingPadding()) {
            preview(Modifier.fillMaxWidth().heightIn(max = 380.dp).padding(8.dp))
            controls(Modifier.weight(1f))
        }
    }
}
