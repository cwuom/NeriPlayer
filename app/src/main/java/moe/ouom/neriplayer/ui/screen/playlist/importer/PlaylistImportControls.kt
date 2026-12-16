package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriDesign

private val ImportButtonHeight = 52.dp

/** 固定在页面底部的操作区，放在滚动区域之外，不会盖住内容 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportBottomBar(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    // 键盘弹出时底栏已经被盖住，不用再给它让位置
    val bottomInset = if (WindowInsets.isImeVisible) 0.dp else LocalMiniPlayerHeight.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ImportPagePadding)
            .padding(top = 12.dp, bottom = bottomInset + 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
internal fun ImportPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    ImportButton(text, onClick, modifier, enabled, containerColor = colors.primary, contentColor = colors.onPrimary)
}

@Composable
internal fun ImportSecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    ImportButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        enabled = true,
        containerColor = colors.onSurface.copy(alpha = 0.07f),
        contentColor = colors.onSurface
    )
}

@Composable
private fun ImportButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color
) {
    val context = LocalContext.current
    Button(
        onClick = {
            context.performHapticFeedback(HapticFeedbackEffect.Click)
            onClick()
        },
        modifier = modifier.fillMaxWidth().heightIn(min = ImportButtonHeight),
        enabled = enabled,
        shape = NeriDesign.tokens.controlShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
        )
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun ImportCheck(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val fill by animateColorAsState(
        targetValue = if (checked) colors.primary else Color.Transparent,
        label = "playlist-import-check-fill"
    )
    val ring = if (checked) Color.Transparent else colors.outline.copy(alpha = 0.6f)
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .semantics { contentDescription = label }
            .toggleable(
                value = checked,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = 22.dp),
                role = Role.Checkbox
            ) {
                context.performHapticFeedback(HapticFeedbackEffect.Tick)
                onCheckedChange(it)
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier.size(22.dp).clip(CircleShape).background(fill).border(1.5.dp, ring, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (checked) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}
