package moe.ouom.neriplayer.ui.component.playback

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.component.playback/SleepTimerSheet
 * Created: 2026/1/6
 */

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Date
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.units.minute
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.ui.component.common.swapText
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.component.overlay.DialogButtonHeight
import moe.ouom.neriplayer.ui.component.overlay.FilledDialogActionButton
import moe.ouom.neriplayer.ui.component.overlay.SheetActionBar
import moe.ouom.neriplayer.ui.component.overlay.SheetActionRow
import moe.ouom.neriplayer.ui.component.overlay.SheetCard
import moe.ouom.neriplayer.ui.component.overlay.SheetHeader
import moe.ouom.neriplayer.ui.component.overlay.SheetRowInset
import moe.ouom.neriplayer.ui.component.overlay.SheetSecondaryButton
import moe.ouom.neriplayer.ui.component.overlay.SheetSwitchRow
import moe.ouom.neriplayer.ui.component.overlay.rememberSheetContentMaxHeight
import moe.ouom.neriplayer.ui.component.overlay.sheetEdgeFade
import moe.ouom.neriplayer.ui.component.sheet.bottomSheetScrollGuard
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

private const val DefaultMinutes = 30
private val PresetMinutes = listOf(15, 30, 45, 60, 90)
private val CardGap = 12.dp
private val RingSize = 208.dp
private val RingStroke = 8.dp
private const val ActionsMillis = 320
private val ActionsGap = 10.dp

/** 数字逐秒或逐格变化时宽度不变，旁边的文字不会跟着晃。 */
private const val TabularFigures = "tnum"

/** 定时器面板上的几个操作，按下后面板就收起。 */
internal class SleepTimerActions(
    val onStartCountdown: (Int) -> Unit,
    val onStopAfterSong: () -> Unit,
    val onStopAfterPlaylist: () -> Unit,
    val onCancelTimer: () -> Unit
)

@Composable
fun SleepTimerSheet(onDismiss: () -> Unit) {
    val timer = PlayerManager.sleepTimerManager
    val settings = AppContainer.settingsRepo
    val state by timer.timerState.collectAsStateWithLifecycle()
    val finishSong by settings.sleepTimerFinishCurrentOnExpiryFlow.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberStorageSafeScope()
    SleepTimerSheet(
        state = state,
        remaining = timer.formatRemainingTime(),
        finishSong = finishSong,
        onFinishSongChange = { scope.launch { settings.setSleepTimerFinishCurrentOnExpiry(it) } },
        actions = SleepTimerActions(
            onStartCountdown = { minutes -> timer.startCountdown(minutes, finishSong) },
            onStopAfterSong = timer::startFinishCurrent,
            onStopAfterPlaylist = timer::startFinishPlaylist,
            onCancelTimer = { timer.cancel() }
        ),
        onDismiss = onDismiss
    )
}

private class ShownTimer(val state: SleepTimerState, val remaining: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SleepTimerSheet(
    state: SleepTimerState,
    remaining: String,
    finishSong: Boolean,
    onFinishSongChange: (Boolean) -> Unit,
    actions: SleepTimerActions,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // 开始和取消都会让内容换一副样子、高度也变，收起动画会被打断；所以收起时画面停在按下的那一刻
    var closingWith by remember { mutableStateOf<ShownTimer?>(null) }
    val shown = closingWith ?: ShownTimer(state, remaining)
    fun closeAfter(action: () -> Unit) {
        if (closingWith != null) return
        closingWith = shown
        action()
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }
    DensityScaledModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        SleepTimerContent(
            state = shown.state,
            remaining = shown.remaining,
            finishSong = finishSong,
            onFinishSongChange = onFinishSongChange,
            actions = SleepTimerActions(
                onStartCountdown = { minutes -> closeAfter { actions.onStartCountdown(minutes) } },
                onStopAfterSong = { closeAfter(actions.onStopAfterSong) },
                onStopAfterPlaylist = { closeAfter(actions.onStopAfterPlaylist) },
                onCancelTimer = { closeAfter(actions.onCancelTimer) }
            )
        )
    }
}

/** 没有定时器时直接选时间；计时中先显示剩余时间，点「更改」再回到选时间的样子。 */
@Composable
internal fun SleepTimerContent(
    state: SleepTimerState,
    remaining: String,
    finishSong: Boolean,
    onFinishSongChange: (Boolean) -> Unit,
    actions: SleepTimerActions
) {
    var changing by rememberSaveable { mutableStateOf(false) }
    val choosing = changing || !state.isActive
    val ruler = rememberMinuteRulerState(initialMinutes(state))
    val scroll = rememberScrollState()
    Column(Modifier.heightIn(max = rememberSheetContentMaxHeight())) {
        SheetHeader(stringResource(CoreCommonR.string.sleep_timer_title))
        Column(
            Modifier
                .weight(1f, fill = false)
                .sheetEdgeFade(
                    color = MaterialTheme.colorScheme.surface,
                    hiddenAbove = { scroll.value },
                    hiddenBelow = { scroll.maxValue - scroll.value }
                )
                .bottomSheetScrollGuard()
                .verticalScroll(scroll)
        ) {
            // 卡片一直在，只换里面的内容，切换时面板不会空一下
            SheetCard {
                AnimatedContent(choosing, transitionSpec = { swapText() }, label = "sleep_timer_mode") { picking ->
                    if (picking) CountdownPicker(ruler, finishSong, onFinishSongChange) else RunningTimer(state, remaining)
                }
            }
            AnimatedVisibility(
                visible = choosing,
                enter = expandVertically(NeriMotion.smooth(), expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(NeriMotion.smooth(), shrinkTowards = Alignment.Top) + fadeOut()
            ) {
                StopAfterCard(state, actions.onStopAfterSong, actions.onStopAfterPlaylist)
            }
        }
        SheetActionBar {
            TimerActions(
                choosing = choosing,
                onCancelTimer = actions.onCancelTimer,
                onConfirm = { if (choosing) actions.onStartCountdown(ruler.minutes) else changing = true }
            )
        }
    }
}

private fun initialMinutes(state: SleepTimerState): Int =
    (state.totalMillis / 1.minute).toInt().takeIf { it > 0 } ?: DefaultMinutes

/** 点「更改」后，主按钮从半宽长到整宽、换成「开始倒计时」，旁边的取消按钮随之让出位置。 */
@Composable
private fun TimerActions(choosing: Boolean, onCancelTimer: () -> Unit, onConfirm: () -> Unit) {
    val cancelShare by animateFloatAsState(
        targetValue = if (choosing) 0f else 1f,
        animationSpec = tween(ActionsMillis, easing = NeriMotion.Emphasized),
        label = "sleep_timer_cancel"
    )
    Row {
        if (cancelShare > 0f) {
            SheetSecondaryButton(
                onClick = onCancelTimer,
                modifier = Modifier.weight(cancelShare).graphicsLayer { alpha = cancelShare }
            ) {
                Text(
                    stringResource(CoreCommonR.string.sleep_timer_cancel),
                    color = MaterialTheme.colorScheme.error,
                    // 收窄途中不折行，否则按钮会忽然变高
                    softWrap = cancelShare == 1f
                )
            }
            Spacer(Modifier.width(ActionsGap * cancelShare))
        }
        FilledDialogActionButton(
            onClick = onConfirm,
            modifier = Modifier.weight(1f).heightIn(min = DialogButtonHeight)
        ) {
            AnimatedContent(
                targetState = if (choosing) CoreCommonR.string.sleep_timer_start_countdown else CoreCommonR.string.sleep_timer_change,
                transitionSpec = { swapText() },
                contentAlignment = Alignment.Center,
                label = "sleep_timer_confirm"
            ) { label -> Text(stringResource(label), textAlign = TextAlign.Center) }
        }
    }
}

@Composable
private fun CountdownPicker(ruler: MinuteRulerState, finishSong: Boolean, onFinishSongChange: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    Column {
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val label = pluralStringResource(AppR.plurals.sleep_timer_minutes, ruler.minutes, ruler.minutes)
            Text(
                text = emphasizeNumber(label, ruler.minutes, MaterialTheme.typography.displayMedium),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            StopTime(ruler.minutes.minute, finishSong, Modifier.padding(top = 4.dp))
            MinuteRuler(ruler, label, Modifier.padding(top = 14.dp, bottom = 14.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = SheetRowInset),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PresetMinutes.forEach { minutes ->
                    PresetPill(minutes, ruler.minutes == minutes, Modifier.weight(1f)) {
                        scope.launch { ruler.animateTo(minutes) }
                    }
                }
            }
        }
        SheetSwitchRow(
            title = stringResource(CoreCommonR.string.sleep_timer_finish_song_first),
            checked = finishSong,
            onCheckedChange = onFinishSongChange
        )
    }
}

/** 「30 分钟」里只把数字放大；各语言的数字位置不同，所以从成句的文字里找。 */
private fun emphasizeNumber(label: String, number: Int, style: TextStyle): AnnotatedString = buildAnnotatedString {
    append(label)
    val digits = number.toString()
    val start = label.indexOf(digits)
    if (start >= 0) {
        addStyle(
            SpanStyle(fontSize = style.fontSize, fontWeight = FontWeight.SemiBold, fontFeatureSettings = TabularFigures),
            start,
            start + digits.length
        )
    }
}

@Composable
private fun PresetPill(minutes: Int, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = pluralStringResource(AppR.plurals.sleep_timer_minutes, minutes, minutes)
    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(if (NeriDesign.isClean) CircleShape else neriRoundedShape(12.dp))
            .background(if (selected) colors.primary.copy(alpha = 0.14f) else colors.onSurface.copy(alpha = 0.05f))
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = minutes.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.primary else colors.onSurface
        )
    }
}

/** 不按时间，而是按歌曲停止：点一下就生效。 */
@Composable
private fun StopAfterCard(state: SleepTimerState, onSong: () -> Unit, onPlaylist: () -> Unit) {
    SheetCard(Modifier.padding(top = CardGap)) {
        StopAfterRow(
            title = stringResource(CoreCommonR.string.sleep_timer_finish_current),
            icon = Icons.Outlined.MusicNote,
            active = state.isActive && state.mode == SleepTimerMode.FINISH_CURRENT,
            onClick = onSong
        )
        StopAfterRow(
            title = stringResource(CoreCommonR.string.sleep_timer_finish_playlist),
            icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
            active = state.isActive && state.mode == SleepTimerMode.FINISH_PLAYLIST,
            onClick = onPlaylist
        )
    }
}

@Composable
private fun StopAfterRow(title: String, icon: ImageVector, active: Boolean, onClick: () -> Unit) {
    SheetActionRow(title, icon, onClick, trailing = {
        if (active) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = stringResource(CoreCommonR.string.sleep_timer_running),
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    })
}

@Composable
private fun RunningTimer(state: SleepTimerState, remaining: String) {
    when (state.mode) {
        SleepTimerMode.FINISH_CURRENT ->
            RunningRule(Icons.Outlined.MusicNote, stringResource(CoreCommonR.string.sleep_timer_finish_current))
        SleepTimerMode.FINISH_PLAYLIST ->
            RunningRule(
                Icons.AutoMirrored.Outlined.PlaylistPlay,
                stringResource(CoreCommonR.string.sleep_timer_finish_playlist)
            )
        else -> RunningCountdown(state, remaining)
    }
}

@Composable
private fun RunningCountdown(state: SleepTimerState, remaining: String) {
    val colors = MaterialTheme.colorScheme
    val left = if (state.totalMillis > 0L) state.remainingMillis.toFloat() / state.totalMillis else 0f
    val track = colors.onSurface.copy(alpha = 0.07f)
    val finishSong = state.mode == SleepTimerMode.COUNTDOWN_FINISH_CURRENT
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = SheetRowInset, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Box(
            modifier = Modifier.size(RingSize).drawBehind {
                val stroke = Stroke(RingStroke.toPx(), cap = StrokeCap.Round)
                val inset = stroke.width / 2f
                val arc = Size(size.width - stroke.width, size.height - stroke.width)
                drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = stroke)
                drawArc(colors.primary, -90f, 360f * left.coerceIn(0f, 1f), false, Offset(inset, inset), arc, style = stroke)
            },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = remaining,
                style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = TabularFigures),
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface
            )
        }
        StopTime(state.remainingMillis, finishSong)
    }
}

@Composable
private fun RunningRule(icon: ImageVector, text: String) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = SheetRowInset, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(colors.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) { Icon(icon, contentDescription = null, Modifier.size(30.dp), tint = colors.primary) }
        Text(text, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, textAlign = TextAlign.Center)
    }
}

/** 直接写出几点停，省得自己算。 */
@Composable
private fun StopTime(millisFromNow: Long, finishSong: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val now by rememberMinuteClock()
    val time = remember(context, now, millisFromNow) { stopClock(context, now + millisFromNow) }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.Bedtime, contentDescription = null, Modifier.size(16.dp), tint = color)
        Text(
            text = stringResource(
                if (finishSong) CoreCommonR.string.sleep_timer_stops_after_song_at else CoreCommonR.string.sleep_timer_stops_at,
                time
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = color
        )
    }
}

private fun stopClock(context: Context, at: Long): String = DateFormat.getTimeFormat(context).format(Date(at))

/** 面板开着跨过整分钟时，停止时间也跟着走。 */
@Composable
private fun rememberMinuteClock() = remember { mutableLongStateOf(System.currentTimeMillis()) }.also { clock ->
    LaunchedEffect(clock) {
        while (true) {
            delay((1.minute - clock.longValue % 1.minute).milliseconds)
            clock.longValue = System.currentTimeMillis()
        }
    }
}
