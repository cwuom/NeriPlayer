package moe.ouom.neriplayer.ui.component.control

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard as MaterialElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import moe.ouom.neriplayer.ui.theme.NeriDesign

private const val CleanCardLift = 0.07f

/** Clean cards carry no shadow: brighter than the page in light mode, lifted off it in dark mode. */
internal val cleanCardColor: Color
    @Composable @ReadOnlyComposable get() {
        val colors = MaterialTheme.colorScheme
        return if (colors.surface.luminance() < 0.5f) {
            colors.onSurface.copy(alpha = CleanCardLift)
        } else {
            colors.surfaceContainerLowest
        }
    }

/** A card for one self-contained block. Material floats it on a shadow, clean sets it flat. */
@Composable
internal fun ElevatedCard(
    modifier: Modifier = Modifier,
    shape: Shape = CardDefaults.elevatedShape,
    content: @Composable ColumnScope.() -> Unit
) {
    if (NeriDesign.isClean) {
        Surface(modifier = modifier, shape = shape, color = cleanCardColor) { Column(content = content) }
    } else {
        MaterialElevatedCard(modifier = modifier, shape = shape, content = content)
    }
}
