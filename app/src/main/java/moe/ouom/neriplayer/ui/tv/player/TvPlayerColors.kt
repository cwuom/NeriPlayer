package moe.ouom.neriplayer.ui.tv.player

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** 播放页一直是深色的：背景是封面的颜色，只有白字在什么封面上都看得清 */
@Composable
internal fun TvPlayerTheme(content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    MaterialTheme(remember(base) { tvPlayerColors(base) }, MaterialTheme.shapes, MaterialTheme.typography) {
        CompositionLocalProvider(LocalContentColor provides Color.White, content = content)
    }
}

internal fun tvPlayerColors(base: ColorScheme): ColorScheme {
    // 浅色主题的主色在黑底上太暗，用它给深色背景准备的那一档
    val accent = if (base.background.luminance() < 0.5f) base.primary else base.inversePrimary
    return darkColorScheme(
        primary = accent,
        onPrimary = Color.Black,
        background = Color(0xFF0B0B0D),
        onBackground = Color.White,
        surface = Color(0xFF121214),
        onSurface = Color.White,
        surfaceVariant = Color(0xFF2A2A2E),
        onSurfaceVariant = Color(0xFFC9C9CE),
        surfaceContainerLowest = Color(0xFF0B0B0D),
        surfaceContainerLow = Color(0xFF161618),
        surfaceContainer = Color(0xFF1B1B1E),
        surfaceContainerHigh = Color(0xFF212125),
        surfaceContainerHighest = Color(0xFF2A2A2E),
        outline = Color(0xFF8E8E94),
        outlineVariant = Color(0xFF3A3A3F)
    )
}
