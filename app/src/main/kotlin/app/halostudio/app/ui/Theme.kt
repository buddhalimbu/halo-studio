package app.halostudio.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Halo {
    val bg = Color(0xFF07080C)
    val surface = Color(0xFF10131B)
    val surfaceHigh = Color(0xFF171B26)
    val line = Color(0xFF232838)
    val accent = Color(0xFF5B8CFF)
    val accent2 = Color(0xFF9B6BFF)
    val live = Color(0xFFFF3B5C)
    val good = Color(0xFF2EE6A6)
    val warn = Color(0xFFFFB547)
    val text = Color(0xFFE9ECF5)
    val muted = Color(0xFF8A91A8)
    val mono = FontFamily.Monospace
}

@Composable
fun HaloTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Halo.accent, secondary = Halo.accent2, background = Halo.bg, surface = Halo.surface,
            surfaceVariant = Halo.surfaceHigh, onSurface = Halo.text, onBackground = Halo.text, error = Halo.live,
            outline = Halo.line,
        ),
        typography = Typography(
            titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
            titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
            bodyMedium = TextStyle(fontSize = 14.sp),
            labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
        ),
        content = content,
    )
}
