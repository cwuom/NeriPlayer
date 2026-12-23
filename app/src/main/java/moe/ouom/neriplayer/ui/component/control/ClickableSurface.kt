package moe.ouom.neriplayer.ui.component.control

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import moe.ouom.neriplayer.ui.theme.NeriDesign

/** Tappable surface. Material keeps its ripple; Clean sinks the surface and its border together. */
@Composable
internal fun ClickableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RectangleShape,
    color: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = contentColorFor(color),
    border: BorderStroke? = null,
    content: @Composable () -> Unit
) {
    if (!NeriDesign.isClean) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            color = color,
            contentColor = contentColor,
            border = border,
            content = content
        )
        return
    }
    Box(
        modifier = modifier
            .cleanPressable(
                onClick = onClick,
                shape = shape,
                container = { color },
                ink = contentColor,
                enabled = enabled
            )
            .then(if (border != null) Modifier.border(border, shape) else Modifier),
        propagateMinConstraints = true
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor, content = content)
    }
}
