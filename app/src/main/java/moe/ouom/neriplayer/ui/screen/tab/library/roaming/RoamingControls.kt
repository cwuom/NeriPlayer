package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.component.common.NeriChoiceChip
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticFilledTonalButton
import moe.ouom.neriplayer.ui.screen.local.horizontalFadingEdges
import moe.ouom.neriplayer.ui.theme.NeriMotion

internal val StageInset = 20.dp
internal val StageRowHeight = 48.dp
private val ChipGap = 8.dp
private val ChipLead = 12.dp
private val MaxLabelWidth = 96.dp
internal val RoamingButtonHeight = 52.dp
private val ButtonGap = 10.dp
private val ButtonIcon = 24.dp
private val ButtonIconGap = 6.dp
private val ButtonInset = 20.dp

/**
 * 一行可选的胶囊，左边是项目名。能同时选几个、再点一下是不是取消，都由 [onClick] 决定。
 *
 * 刚选中的那个已经完整露着就不滚，被切掉一截时刚好滑到看全
 */
@Composable
internal fun RoamingChipRow(label: String, labelWidth: Dp, options: List<String>, chosen: Set<Int>, onClick: (Int) -> Unit) {
    val scroll = rememberScrollState()
    val places = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val lead = with(LocalDensity.current) { ChipLead.toPx() }
    var before by remember { mutableStateOf(emptySet<Int>()) }
    var latest by remember { mutableIntStateOf(-1) }
    LaunchedEffect(chosen) {
        (chosen - before).minOrNull()?.let { latest = it }
        before = chosen
    }
    val place = places[latest]
    LaunchedEffect(latest, place) {
        if (place == null) return@LaunchedEffect
        revealing(place.first + lead, place.second + lead, scroll.value, scroll.viewportSize, lead)?.let { scroll.animateScrollTo(it, NeriMotion.smooth()) }
    }
    Row(Modifier.padding(start = StageInset).heightIn(min = StageRowHeight), verticalAlignment = Alignment.CenterVertically) {
        RoamingRowLabel(label, Modifier.width(labelWidth))
        Row(
            Modifier.horizontalFadingEdges(scroll).horizontalScroll(scroll).padding(start = ChipLead, end = StageInset),
            horizontalArrangement = Arrangement.spacedBy(ChipGap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            options.forEachIndexed { index, option ->
                NeriChoiceChip(
                    selected = index in chosen,
                    onClick = { onClick(index) },
                    label = option,
                    modifier = Modifier.onPlaced {
                        val left = it.positionInParent().x
                        places[index] = left to left + it.size.width
                    },
                    multiSelect = true
                )
            }
        }
    }
}

/** 选中的已经完整露着就不动，返回空；被切掉一截时滑到刚好看全，旁边再多露一点 */
internal fun revealing(start: Float, end: Float, scrolled: Int, viewport: Int, lead: Float): Int? = when {
    viewport <= 0 -> null
    start < scrolled -> (start - lead).roundToInt().coerceAtLeast(0)
    end > scrolled + viewport -> (end + lead * 2 - viewport).roundToInt().coerceAtLeast(0)
    else -> null
}

@Composable
internal fun RoamingRowLabel(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
    maxLines = 1, overflow = TextOverflow.Ellipsis
)

/** 几行的项目名一样宽，后面的才对得齐 */
@Composable
internal fun widestLabel(@StringRes vararg labels: Int): Dp {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val widest = labels.map { stringResource(it) }.maxOf { measurer.measure(it, style, maxLines = 1).size.width }
    return with(LocalDensity.current) { widest.toDp() }.coerceAtMost(MaxLabelWidth)
}

/** 开始和结束漫游是同一个位置：没开始时是主按钮，开始以后让到次要的样子 */
@Composable
internal fun RoamingButton(
    active: Boolean, starting: Boolean, enabled: Boolean, onStart: () -> Unit, onStop: () -> Unit, modifier: Modifier = Modifier
) = AnimatedContent(
    targetState = active,
    modifier = modifier,
    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
    label = "roaming-button"
) { stop ->
    if (stop) HapticFilledTonalButton(onStop, Modifier.fillMaxWidth().heightIn(min = RoamingButtonHeight)) {
        if (starting) {
            CircularProgressIndicator(Modifier.size(ButtonIcon).padding(2.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            Spacer(Modifier.width(ButtonIconGap))
            ButtonText(stringResource(CoreCommonR.string.roaming_stop))
        } else ButtonContent(Icons.Rounded.Stop, stringResource(CoreCommonR.string.roaming_stop))
    }
    else HapticButton(onStart, Modifier.fillMaxWidth().heightIn(min = RoamingButtonHeight), enabled) {
        ButtonContent(Icons.Rounded.PlayArrow, stringResource(CoreCommonR.string.roaming_start))
    }
}

@Composable
internal fun RowScope.ButtonContent(icon: ImageVector, text: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonIcon))
    Spacer(Modifier.width(ButtonIconGap))
    ButtonText(text)
}

@Composable
private fun RowScope.ButtonText(text: String) = Text(
    text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
    maxLines = 1, overflow = TextOverflow.Ellipsis
)

/** 两个按钮并排放，哪种语言的字放不下就上下放 */
@Composable
internal fun RoamingButtonPair(
    texts: List<String>, modifier: Modifier = Modifier, first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit
) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    val widest = texts.maxOf { measurer.measure(it, style, maxLines = 1).size.width }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val each = with(LocalDensity.current) { widest.toDp() } + ButtonInset * 2 + ButtonIcon + ButtonIconGap
        if (each * 2 + ButtonGap <= maxWidth) Row(horizontalArrangement = Arrangement.spacedBy(ButtonGap)) {
            first(Modifier.weight(1f))
            second(Modifier.weight(1f))
        } else Column(verticalArrangement = Arrangement.spacedBy(ButtonGap)) {
            first(Modifier.fillMaxWidth())
            second(Modifier.fillMaxWidth())
        }
    }
}
