package moe.ouom.neriplayer.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color

/**
 * Leaves [content] on the palette it was last seen with for as long as it is not [visible].
 *
 * Material keeps its colours in a static composition local, so a new palette recomposes everything
 * below the theme, including pages nobody sees. Providing the old values again hides the change
 * from [content] and Compose skips it. It catches up in one go when it is shown.
 */
@Composable
internal fun HeldPalette(visible: Boolean, content: @Composable () -> Unit) {
    val current = PaletteValues(
        scheme = MaterialTheme.colorScheme,
        target = LocalNeriTargetColorScheme.current,
        monochrome = LocalNeriMonochromePalette.current,
        contentColor = LocalContentColor.current
    )
    val held = remember { HeldPaletteValues(current) }
    if (visible) held.values = current
    val palette = held.values
    // MaterialTheme 会把点按效果和文字样式换回默认值，这两项要还给外层的设置
    val indication = LocalIndication.current
    val textStyle = LocalTextStyle.current
    MaterialTheme(colorScheme = palette.scheme) {
        CompositionLocalProvider(
            LocalNeriTargetColorScheme provides palette.target,
            LocalNeriMonochromePalette provides palette.monochrome,
            LocalContentColor provides palette.contentColor,
            LocalIndication provides indication,
            LocalTextStyle provides textStyle,
            content = content
        )
    }
}

private class PaletteValues(
    val scheme: ColorScheme,
    val target: ColorScheme,
    val monochrome: Boolean,
    val contentColor: Color
)

/** 只在组合里读写，换掉它不需要再触发一次重组 */
private class HeldPaletteValues(var values: PaletteValues)
