package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.component.common.NeriSwitch
import moe.ouom.neriplayer.ui.component.common.SwappingText
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.common.R as CoreCommonR

internal val LyricPanelSpacing = 12.dp
internal val LyricRowPadding = 16.dp
private val RowMinHeight = 66.dp
private val DoneStartPadding = 16.dp
private const val CARD_ALPHA = 0.05f
private const val DIVIDER_ALPHA = 0.08f
private const val DISABLED_ALPHA = 0.38f

/** 歌词设置类面板的外壳：标题在左，完成在右，放不下时可以滚动 */
@Composable
internal fun LyricSettingsPanel(
    @StringRes title: Int,
    onDone: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .bottomSheetScrollGuard()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (NeriDesign.isClean) NeriDesign.tokens.pageHorizontalPadding else 24.dp)
            .padding(top = 4.dp, bottom = 20.dp)
            .windowInsetsPadding(WindowInsets.navigationBars),
        verticalArrangement = Arrangement.spacedBy(LyricPanelSpacing)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).semantics { heading() }
            )
            HapticTextButton(onClick = onDone, contentPadding = PaddingValues(start = DoneStartPadding)) {
                Text(
                    text = stringResource(CoreCommonR.string.action_done),
                    style = MaterialTheme.typography.titleMedium,
                    // 按钮有最小宽度，字要贴着右边，和下面的卡片对齐
                    modifier = Modifier.widthIn(min = ButtonDefaults.MinWidth - DoneStartPadding),
                    textAlign = TextAlign.End
                )
            }
        }
        content()
    }
}

@Composable
internal fun LyricSettingsCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(NeriDesign.tokens.cardShape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = CARD_ALPHA)),
        content = content
    )
}

/**
 * 卡片里的一个开关，整行可点
 *
 * 有没有说明都一样高，开关才能对齐；说明变了只有文字在动
 */
@Composable
internal fun LyricSettingRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    divider: Boolean = true,
    hint: @Composable ColumnScope.() -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    val titleColor by animateColorAsState(
        if (enabled) colors.onSurface else colors.onSurface.copy(alpha = DISABLED_ALPHA), tween(220), "lyric-row-title"
    )
    Row(
        modifier = modifier
            .lyricToggleModifier(enabled, checked, onCheckedChange)
            .rowDivider(visible = divider)
            .heightIn(min = RowMinHeight)
            .padding(horizontal = LyricRowPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LyricRowPadding)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = titleColor)
            hint()
        }
        NeriSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** 画在行的上边，不占高度，两行之间没有缝 */
@Composable
internal fun Modifier.rowDivider(visible: Boolean = true): Modifier {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (visible) DIVIDER_ALPHA else 0f)
    return drawBehind {
        val inset = LyricRowPadding.toPx()
        drawRect(color, Offset(inset, 0f), Size(size.width - inset, 0.5.dp.toPx()))
    }
}

@Composable
internal fun LyricRowHint(text: String?) {
    SwappingText(text, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
}
