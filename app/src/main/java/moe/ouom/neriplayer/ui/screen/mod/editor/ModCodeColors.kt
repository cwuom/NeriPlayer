package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.Severity
import moe.ouom.neriplayer.mod.authoring.script.ScriptStyle

internal class ModCodeColors(
    val text: Int,
    val gutter: Int,
    val currentLine: Int,
    val problemLine: Int,
    val selection: Int,
    val cursor: Int,
    val bracket: Int,
    val match: Int,
    val currentMatch: Int,
    /** 按 [ScriptStyle] 的顺序，只有前几种需要 */
    val styles: IntArray,
    /** 按 [Severity] 的顺序 */
    val marks: IntArray
)

@Composable
internal fun rememberCodeColors(): ModCodeColors {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) {
        val dark = scheme.background.luminance() < 0.5f
        val number = if (dark) Color(0xFFE0B070) else Color(0xFFA35A0A)
        val styles = mapOf(
            ScriptStyle.Comment to scheme.onSurfaceVariant.copy(alpha = 0.72f),
            ScriptStyle.Tag to scheme.primary,
            ScriptStyle.Text to if (dark) Color(0xFFA9CF8E) else Color(0xFF3C7A33),
            ScriptStyle.Number to number,
            ScriptStyle.Keyword to if (dark) Color(0xFFC9A5E8) else Color(0xFF7A3FA0)
        )
        ModCodeColors(
            text = scheme.onBackground.toArgb(),
            gutter = scheme.onSurfaceVariant.copy(alpha = 0.5f).toArgb(),
            currentLine = scheme.onBackground.copy(alpha = 0.05f).toArgb(),
            problemLine = scheme.error.copy(alpha = 0.16f).toArgb(),
            selection = scheme.primary.copy(alpha = 0.28f).toArgb(),
            cursor = scheme.primary.toArgb(),
            bracket = scheme.primary.copy(alpha = 0.26f).toArgb(),
            match = number.copy(alpha = 0.24f).toArgb(),
            currentMatch = number.copy(alpha = 0.55f).toArgb(),
            styles = ScriptStyle.entries.filter(ScriptStyle::colored).map { styles.getValue(it).toArgb() }.toIntArray(),
            marks = Severity.entries.map { severityColor(it, scheme.error, number, scheme.onSurfaceVariant).toArgb() }.toIntArray()
        )
    }
}

private fun severityColor(severity: Severity, error: Color, warning: Color, hint: Color): Color = when (severity) {
    Severity.Error -> error
    Severity.Warning -> warning
    Severity.Hint -> hint
}
