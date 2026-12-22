package moe.ouom.neriplayer.ui.component.control

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button as MaterialButton
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton as MaterialFilledIconButton
import androidx.compose.material3.FilledTonalButton as MaterialFilledTonalButton
import androidx.compose.material3.FilledTonalIconButton as MaterialFilledTonalIconButton
import androidx.compose.material3.IconButton as MaterialIconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton as MaterialOutlinedButton
import androidx.compose.material3.TextButton as MaterialTextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.rememberCleanPressProgress

private val CleanButtonMinHeight = 42.dp
private val CleanButtonMinWidth = 60.dp
private val CleanIconButtonSize = 40.dp
private const val CleanTonalFillAlpha = 0.12f
private const val CleanNeutralFillAlpha = 0.07f

/** Primary action. Clean: a solid accent capsule. */
@Composable
internal fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape,
    colors: ButtonColors = neriFilledButtonColors(),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    if (NeriDesign.isClean) {
        CleanButton(onClick, modifier, enabled, shape, colors, contentPadding, interactionSource, content)
    } else {
        MaterialButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            border = border,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            content = content
        )
    }
}

/** Secondary action. Clean: accent ink on a light wash of the same accent. */
@Composable
internal fun FilledTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.filledTonalShape,
    colors: ButtonColors = neriTonalButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    if (NeriDesign.isClean) {
        CleanButton(onClick, modifier, enabled, shape, colors, contentPadding, null, content)
    } else {
        MaterialFilledTonalButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = contentPadding,
            content = content
        )
    }
}

/** Neutral action. Clean has no outlined controls, so [border] only applies to Material. */
@Composable
internal fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.outlinedShape,
    colors: ButtonColors = neriOutlinedButtonColors(),
    border: BorderStroke? = ButtonDefaults.outlinedButtonBorder(enabled),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    if (NeriDesign.isClean) {
        CleanButton(onClick, modifier, enabled, shape, colors, contentPadding, null, content)
    } else {
        MaterialOutlinedButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            border = border,
            contentPadding = contentPadding,
            content = content
        )
    }
}

/** Low-emphasis action: plain accent text at rest in both styles. */
@Composable
internal fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.textShape,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    if (NeriDesign.isClean) {
        CleanButton(onClick, modifier, enabled, shape, colors, contentPadding, null, content)
    } else {
        MaterialTextButton(
            onClick = onClick,
            modifier = modifier,
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = contentPadding,
            content = content
        )
    }
}

/** Bare icon action. Clean: the glyph dips under the finger over a faint disc. */
@Composable
internal fun IconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    if (!NeriDesign.isClean) {
        MaterialIconButton(onClick = onClick, modifier = modifier, enabled = enabled, content = content)
        return
    }
    val source = remember { MutableInteractionSource() }
    val press = rememberCleanPressProgress(source)
    val ink = LocalContentColor.current
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(CleanIconButtonSize)
            .cleanGlyphPress(progress = { press.value }, ink = ink)
            .clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (enabled) ink else ink.copy(alpha = CleanDisabledContentAlpha),
            content = content
        )
    }
}

@Composable
internal fun FilledIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = IconButtonDefaults.filledShape,
    colors: IconButtonColors = IconButtonDefaults.filledIconButtonColors(),
    content: @Composable () -> Unit
) {
    if (NeriDesign.isClean) {
        CleanFilledIconButton(onClick, modifier, enabled, shape, colors, content)
    } else {
        MaterialFilledIconButton(onClick, modifier, enabled, shape, colors, content = content)
    }
}

@Composable
internal fun FilledTonalIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = IconButtonDefaults.filledShape,
    colors: IconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(),
    content: @Composable () -> Unit
) {
    if (NeriDesign.isClean) {
        CleanFilledIconButton(onClick, modifier, enabled, shape, colors, content)
    } else {
        MaterialFilledTonalIconButton(onClick, modifier, enabled, shape, colors, content = content)
    }
}

@Composable
internal fun neriFilledButtonColors(): ButtonColors = if (NeriDesign.isClean) {
    val colors = MaterialTheme.colorScheme
    cleanButtonColors(container = colors.primary, content = colors.onPrimary)
} else {
    ButtonDefaults.buttonColors()
}

@Composable
internal fun neriTonalButtonColors(): ButtonColors = if (NeriDesign.isClean) {
    val colors = MaterialTheme.colorScheme
    cleanButtonColors(container = colors.primary.copy(alpha = CleanTonalFillAlpha), content = colors.primary)
} else {
    ButtonDefaults.filledTonalButtonColors()
}

@Composable
internal fun neriOutlinedButtonColors(): ButtonColors = if (NeriDesign.isClean) {
    val colors = MaterialTheme.colorScheme
    cleanButtonColors(container = colors.onSurface.copy(alpha = CleanNeutralFillAlpha), content = colors.onSurface)
} else {
    ButtonDefaults.outlinedButtonColors()
}

@Composable
private fun cleanButtonColors(container: Color, content: Color): ButtonColors {
    val ink = MaterialTheme.colorScheme.onSurface
    return ButtonDefaults.buttonColors(
        containerColor = container,
        contentColor = content,
        disabledContainerColor = ink.copy(alpha = CleanRestFillAlpha),
        disabledContentColor = ink.copy(alpha = CleanDisabledContentAlpha)
    )
}

@Composable
private fun CleanButton(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    shape: Shape,
    colors: ButtonColors,
    contentPadding: PaddingValues,
    interactionSource: MutableInteractionSource?,
    content: @Composable RowScope.() -> Unit
) {
    val container = if (enabled) colors.containerColor else colors.disabledContainerColor
    val ink = if (enabled) colors.contentColor else colors.disabledContentColor
    CompositionLocalProvider(
        LocalContentColor provides ink,
        LocalTextStyle provides LocalTextStyle.current.merge(MaterialTheme.typography.labelLarge)
    ) {
        Row(
            modifier = modifier
                .minimumInteractiveComponentSize()
                .cleanPressable(
                    onClick = onClick,
                    shape = shape,
                    container = { container },
                    ink = ink,
                    enabled = enabled,
                    interactionSource = interactionSource
                )
                .defaultMinSize(minWidth = CleanButtonMinWidth, minHeight = CleanButtonMinHeight)
                .padding(contentPadding),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

@Composable
private fun CleanFilledIconButton(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    shape: Shape,
    colors: IconButtonColors,
    content: @Composable () -> Unit
) {
    val container = if (enabled) colors.containerColor else colors.disabledContainerColor
    val ink = if (enabled) colors.contentColor else colors.disabledContentColor
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(CleanIconButtonSize)
            .cleanPressable(
                onClick = onClick,
                shape = shape,
                container = { container },
                ink = ink,
                enabled = enabled
            ),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides ink, content = content)
    }
}

/** Round action that floats above content. Clean: a circle with a soft contact shadow. */
@Composable
internal fun FloatingActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = false,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    if (!NeriDesign.isClean) {
        if (small) {
            androidx.compose.material3.SmallFloatingActionButton(
                onClick = onClick,
                modifier = modifier,
                containerColor = colors.secondaryContainer,
                content = content
            )
        } else {
            androidx.compose.material3.FloatingActionButton(onClick = onClick, modifier = modifier, content = content)
        }
        return
    }
    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
        Box(
            modifier = modifier
                .size(if (small) 42.dp else 54.dp)
                .cleanPressable(
                    onClick = onClick,
                    shape = CircleShape,
                    container = { colors.surfaceContainerHigh },
                    ink = colors.onSurface,
                    shadowElevation = if (small) 4.dp else 8.dp
                ),
            contentAlignment = Alignment.Center
        ) { content() }
    }
}
