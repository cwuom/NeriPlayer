package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignController
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignProgress
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignUpdate
import moe.ouom.neriplayer.core.player.lyrics.align.LyricOffsetUpdate
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.ui.component.common.swapText
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentActions
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentProgress
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentStatus
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentStatusText
import moe.ouom.neriplayer.ui.component.lyrics.installStatus
import moe.ouom.neriplayer.ui.component.lyrics.progressStatus
import moe.ouom.neriplayer.ui.component.lyrics.rememberLyricAlignController
import moe.ouom.neriplayer.ui.component.lyrics.rememberWordAlignmentActions
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.common.R as CoreCommonR

private val CalibrationRowHeight = 56.dp

/** 一次自动校准；面板关掉或者换歌就停下 */
@Stable
internal class LyricOffsetCalibrationState {
    /** 为空时还没有校准过，或者刚开始、被取消了 */
    var update by mutableStateOf<LyricOffsetUpdate?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    private var calibratedTo: Long? = null

    fun toggle() {
        running = !running
        update = null
    }

    /**
     * 没有装模型时一直等着，装好以后接着做；[apply] 收到总的偏移
     *
     * 点了取消，或者等的时候自己动了尺子（[offset] 变了），就不再改它
     */
    suspend fun follow(updates: Flow<LyricOffsetUpdate>, offset: () -> Long, apply: (Long) -> Unit) {
        if (!running) return
        val before = offset()
        val result = updates.takeWhile { running && offset() == before }.onEach { update = it }.firstOrNull { !it.unfinished }
        if (!running) return
        if (result is LyricOffsetUpdate.Measured) {
            apply(result.lyricOffsetMs)
            calibratedTo = offset()
        }
        if (result == null) update = null
        running = false
    }

    /** 校准以后用户又动过尺子，就不再说已经同步 */
    fun shownFor(offset: Long): LyricOffsetUpdate? =
        update.takeUnless { it is LyricOffsetUpdate.Measured && calibratedTo != offset }

    private val LyricOffsetUpdate.unfinished: Boolean
        get() = this is LyricAlignProgress && (pending || this == LyricAlignUpdate.Idle)
}

internal fun offsetCalibrationStatus(setup: LyricAlignSetup, update: LyricOffsetUpdate?): WordAlignmentStatus =
    when (update) {
        null -> WordAlignmentStatus(CoreCommonR.string.lyric_offset_calibrate_desc)
        LyricAlignUpdate.Idle -> installStatus(setup.install, CoreCommonR.string.lyric_offset_calibrate_model)
        is LyricOffsetUpdate.Measured -> WordAlignmentStatus(CoreCommonR.string.lyric_offset_calibrated)
        LyricOffsetUpdate.Uneven -> WordAlignmentStatus(CoreCommonR.string.lyric_offset_uneven)
        // 下面两种在生成逐词时间时说的是保持原来的歌词，这里没有动的是偏移
        LyricAlignUpdate.NoMatch -> WordAlignmentStatus(CoreCommonR.string.lyric_offset_no_match)
        LyricAlignUpdate.Failed -> WordAlignmentStatus(CoreCommonR.string.lyric_offset_failed)
        is LyricAlignProgress -> progressStatus(update)
    }

/** 尺子下面的一行：听一遍歌，把偏移调到和歌声同步 */
@Composable
internal fun LyricOffsetCalibration(song: SongItem, state: LyricBehaviorSheetState, onCalibrated: (Long) -> Unit) {
    val controller by rememberLyricAlignController()
    val shown = LocalShownLyrics.current
    controller?.let { LyricOffsetCalibration(it, shown, song, state, onCalibrated) }
}

@Composable
internal fun LyricOffsetCalibration(
    controller: LyricAlignController,
    shown: ShownLyrics?,
    song: SongItem,
    state: LyricBehaviorSheetState,
    onCalibrated: (Long) -> Unit
) {
    val setup by controller.state.collectAsStateWithLifecycle()
    if (shown == null || !shown.wordAlignment.hasOffset || !setup.supported) return
    val calibration = remember(shown.wordAlignment) { LyricOffsetCalibrationState() }
    // 总的偏移里，除了用户给这首歌调的，其余是歌词来源自带的
    val sourceOffset by rememberUpdatedState(shown.offsetMs - song.userLyricOffsetMs)
    val select by rememberUpdatedState(onCalibrated)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(calibration, calibration.running, lifecycle) {
        // 页面看不见时停下，回来接着做
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            calibration.follow(shown.wordAlignment.measureOffset(), state::currentOffset) { total -> select(total - sourceOffset) }
        }
    }
    LyricOffsetCalibrationRow(
        status = offsetCalibrationStatus(setup, calibration.shownFor(state.currentOffset)),
        running = calibration.running,
        onToggle = calibration::toggle,
        onAction = rememberWordAlignmentActions(controller, enableOnImport = false) {}
    )
}

@Composable
internal fun LyricOffsetCalibrationRow(
    status: WordAlignmentStatus,
    running: Boolean,
    onToggle: () -> Unit,
    onAction: (WordAlignmentAction) -> Unit
) {
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .rowDivider()
                .heightIn(min = CalibrationRowHeight)
                .padding(horizontal = LyricRowPadding, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LyricRowPadding)
        ) {
            Column(Modifier.weight(1f)) {
                WordAlignmentStatusText(status, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
                WordAlignmentActions(status.actions, onAction)
            }
            CalibrateButton(running, onToggle)
        }
        // 贴着卡片的下边，出现和消失都不改变高度
        WordAlignmentProgress(
            progress = status.progress,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = LyricRowPadding)
                .padding(bottom = 6.dp)
        )
    }
}

@Composable
private fun CalibrateButton(running: Boolean, onClick: () -> Unit) {
    HapticTextButton(
        onClick = onClick,
        // 字要贴着右边，和上面的数值对齐
        modifier = Modifier.defaultMinSize(minWidth = 1.dp),
        contentPadding = PaddingValues(start = LyricRowPadding)
    ) {
        AnimatedContent(
            targetState = if (running) CoreCommonR.string.action_cancel else CoreCommonR.string.lyric_offset_calibrate,
            transitionSpec = { swapText() },
            contentAlignment = Alignment.CenterEnd,
            label = "calibrate-button"
        ) { label -> Text(stringResource(label), style = MaterialTheme.typography.labelLarge) }
    }
}
