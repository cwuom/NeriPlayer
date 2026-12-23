package moe.ouom.neriplayer.ui.component.control

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField as MaterialOutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.R as ComposeUiR
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriInputFieldShape

/*
 * Text inputs. Material keeps the outlined field. Clean fills the field and keeps the label inside,
 * so no outline notch ever cuts a dark gap into the fill; focus shows as a soft accent ring.
 * [colors] only applies to Material.
 */

@Composable
internal fun OutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    shape: Shape = defaultFieldShape(),
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors()
) {
    if (!NeriDesign.isClean) {
        MaterialOutlinedTextField(
            value, onValueChange, modifier, enabled, readOnly, textStyle,
            label, placeholder, leadingIcon, trailingIcon, null, null, supportingText, isError,
            visualTransformation, keyboardOptions, keyboardActions, singleLine, maxLines, minLines,
            null, shape, colors
        )
        return
    }
    val field = CleanField(
        text = value,
        enabled = enabled,
        singleLine = singleLine,
        isError = isError,
        shape = shape,
        visualTransformation = visualTransformation,
        interactionSource = remember { MutableInteractionSource() },
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        supportingText = supportingText
    )
    val ink = cleanFieldInk(textStyle, enabled)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.cleanFieldSize(isError),
        enabled = enabled,
        readOnly = readOnly,
        textStyle = ink,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        visualTransformation = visualTransformation,
        interactionSource = field.interactionSource,
        cursorBrush = SolidColor(cleanFieldAccent(isError)),
        decorationBox = { inner -> CleanFieldDecoration(field, inner) }
    )
}

@Composable
internal fun OutlinedTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    shape: Shape = defaultFieldShape(),
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors()
) {
    if (!NeriDesign.isClean) {
        MaterialOutlinedTextField(
            value, onValueChange, modifier, enabled, readOnly, textStyle,
            label, placeholder, leadingIcon, trailingIcon, null, null, supportingText, isError,
            visualTransformation, keyboardOptions, keyboardActions, singleLine, maxLines, minLines,
            null, shape, colors
        )
        return
    }
    val field = CleanField(
        text = value.text,
        enabled = enabled,
        singleLine = singleLine,
        isError = isError,
        shape = shape,
        visualTransformation = visualTransformation,
        interactionSource = remember { MutableInteractionSource() },
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        supportingText = supportingText
    )
    val ink = cleanFieldInk(textStyle, enabled)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.cleanFieldSize(isError),
        enabled = enabled,
        readOnly = readOnly,
        textStyle = ink,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        visualTransformation = visualTransformation,
        interactionSource = field.interactionSource,
        cursorBrush = SolidColor(cleanFieldAccent(isError)),
        decorationBox = { inner -> CleanFieldDecoration(field, inner) }
    )
}

private class CleanField(
    val text: String,
    val enabled: Boolean,
    val singleLine: Boolean,
    val isError: Boolean,
    val shape: Shape,
    val visualTransformation: VisualTransformation,
    val interactionSource: MutableInteractionSource,
    val label: @Composable (() -> Unit)?,
    val placeholder: @Composable (() -> Unit)?,
    val leadingIcon: @Composable (() -> Unit)?,
    val trailingIcon: @Composable (() -> Unit)?,
    val supportingText: @Composable (() -> Unit)?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CleanFieldDecoration(field: CleanField, inner: @Composable () -> Unit) {
    TextFieldDefaults.DecorationBox(
        value = field.text,
        innerTextField = inner,
        enabled = field.enabled,
        singleLine = field.singleLine,
        visualTransformation = field.visualTransformation,
        interactionSource = field.interactionSource,
        isError = field.isError,
        label = field.label,
        placeholder = field.placeholder,
        leadingIcon = field.leadingIcon,
        trailingIcon = field.trailingIcon,
        supportingText = field.supportingText,
        shape = field.shape,
        colors = cleanFieldColors(),
        // 描边画在底色这一层：外层修饰符会把下方的辅助文字也圈进去
        container = { CleanFieldContainer(field) }
    )
}

@Composable
private fun CleanFieldContainer(field: CleanField) {
    val colors = MaterialTheme.colorScheme
    val focused by field.interactionSource.collectIsFocusedAsState()
    val ring by animateColorAsState(
        targetValue = when {
            field.isError -> colors.error.copy(alpha = 0.7f)
            focused -> colors.primary.copy(alpha = 0.55f)
            else -> Color.Transparent
        },
        animationSpec = NeriMotion.smooth(),
        label = "clean_field_ring"
    )
    val fill = colors.onSurface.copy(alpha = if (field.enabled) CleanRestFillAlpha else CleanRestFillAlpha / 2f)
    Spacer(
        Modifier
            .background(fill, field.shape)
            .border(1.2.dp, ring, field.shape)
    )
}

@Composable
private fun Modifier.cleanFieldSize(isError: Boolean): Modifier {
    val message = stringResource(ComposeUiR.string.default_error_message)
    return (if (isError) semantics { error(message) } else this)
        .defaultMinSize(minWidth = TextFieldDefaults.MinWidth, minHeight = TextFieldDefaults.MinHeight)
}

@Composable
private fun cleanFieldInk(textStyle: TextStyle, enabled: Boolean): TextStyle {
    val ink = MaterialTheme.colorScheme.onSurface
    val color = textStyle.color.takeOrElse {
        if (enabled) ink else ink.copy(alpha = CleanDisabledContentAlpha)
    }
    return textStyle.merge(color = color)
}

@Composable
private fun cleanFieldAccent(isError: Boolean): Color =
    if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary

@Composable
private fun defaultFieldShape(): Shape =
    if (NeriDesign.isClean) neriInputFieldShape() else OutlinedTextFieldDefaults.shape

@Composable
private fun cleanFieldColors(): TextFieldColors {
    val hint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    return TextFieldDefaults.colors(focusedPlaceholderColor = hint, unfocusedPlaceholderColor = hint)
}
