package app.halostudio.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val LiveRed = Color(0xFFFF4D5A)
val OkGreen = Color(0xFF3DD68C)
val WarnAmber = Color(0xFFFFB547)

@Composable
fun StudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = LiveRed,
            secondary = Color(0xFF7AA7FF),
            background = Color(0xFF0E1014),
            surface = Color(0xFF15181E),
            surfaceVariant = Color(0xFF1E222A),
        ),
        content = content,
    )
}
