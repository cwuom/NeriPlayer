package moe.ouom.neriplayer.ui.screen.nowplaying.lyrics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignController
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignUpdate
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAligner
import moe.ouom.neriplayer.core.player.lyrics.align.LyricOffsetUpdate
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.parser.hasRealLineTimes
import moe.ouom.neriplayer.ui.component.lyrics.SongWordAlignment
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentActions
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentProgress
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentStatusText
import moe.ouom.neriplayer.ui.component.lyrics.rememberWordAlignmentActions
import moe.ouom.neriplayer.ui.component.lyrics.rememberLyricAlignController
import moe.ouom.neriplayer.ui.component.lyrics.wordAlignmentStatus
import moe.ouom.neriplayer.common.R as CoreCommonR

/** 正在运行的应用所用的对齐；播放器没有启动时没有 */
internal val RunningLyricAligner: () -> LyricAligner? = LyricWordAlignment::alignerOrNull

/**
 * 播放页当前这份歌词的逐词对齐
 *
 * 播放页只读 [aligned]，它在算完时变一次；[update] 里的进度一直在变，只给歌词设置面板看
 */
@Stable
internal class NowPlayingWordAlignment(
    private val song: SongItem?,
    val lyrics: List<LyricEntry>,
    private val lyricOffsetMs: () -> Long,
    private val findAligner: () -> LyricAligner?
) {
    var update by mutableStateOf<LyricAlignUpdate>(LyricAlignUpdate.Idle)
        private set

    val aligned: AlignedLyrics? by derivedStateOf { (update as? LyricAlignUpdate.Aligned)?.lyrics }

    /** 没有时间的歌词，偏移没有东西可以对 */
    val hasOffset: Boolean = lyrics.hasRealLineTimes()

    private var aligner by mutableStateOf<LyricAligner?>(null)

    /** 页面看得见时才对齐，看不见就停下 */
    fun following(lifecycle: Lifecycle): suspend CoroutineScope.() -> Unit = { follow(lifecycle) }

    private suspend fun follow(lifecycle: Lifecycle) {
        val song = song ?: return
        val aligner = withContext(Dispatchers.IO) { findAligner() } ?: return
        this.aligner = aligner
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            aligner.align(song, lyrics, lyricOffsetMs).collect { update = it }
        }
    }

    /** 歌词自带逐词时间时，换成听出来的，或者换回原来的 */
    fun recalibrate(enabled: Boolean) {
        if (song == null) return
        if (enabled) aligner?.recalibrate(song, lyrics) else aligner?.restore(lyrics)
    }

    fun measureOffset(): Flow<LyricOffsetUpdate> {
        val aligner = aligner
        return if (song == null || aligner == null) emptyFlow() else aligner.measureOffset(song, lyrics, lyricOffsetMs)
    }

    /** 偏移存下以后调用。正在显示的还是原来的歌词时，这次调的是它的时间，不是听出来的时间 */
    fun onOffsetCommitted() {
        if (song != null && aligned == null) aligner?.forgetOffset(song, lyrics)
    }
}

/** 换歌或换歌词后立刻回到没有结果的状态，不会把上一份套到新歌词上 */
@Composable
internal fun rememberNowPlayingWordAlignment(
    song: SongItem?,
    lyrics: List<LyricEntry>,
    lyricOffsetMs: Long,
    findAligner: () -> LyricAligner?
): NowPlayingWordAlignment {
    val offset = rememberUpdatedState(lyricOffsetMs)
    val alignment = remember(song?.stableKey(), lyrics) {
        NowPlayingWordAlignment(song, lyrics, offset::value, findAligner)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(alignment, lifecycle, alignment.following(lifecycle))
    return alignment
}

/** 算出逐词时间以后换上，否则原样返回 */
@Composable
internal fun rememberWordTimedLyrics(source: LoadedLyricsState, alignment: NowPlayingWordAlignment): LoadedLyricsState {
    val aligned = alignment.aligned
    return remember(source, aligned) { if (aligned == null) source else source.withWordTimes(aligned) }
}

/** 歌词设置面板里的一行：开关，以及这首歌对到哪一步 */
@Composable
internal fun LyricWordAlignmentToggle() {
    val controller by rememberLyricAlignController()
    controller?.let { LyricWordAlignmentToggle(it) }
}

@Composable
internal fun LyricWordAlignmentToggle(controller: LyricAlignController) {
    val setup by controller.state.collectAsStateWithLifecycle()
    val alignment = LocalShownLyrics.current?.wordAlignment
    Column {
        LyricWordAlignmentItem(
            setup = setup,
            song = alignment?.let { SongWordAlignment(it.lyrics, it.update) },
            onEnabledChange = controller::setEnabled,
            onAction = rememberWordAlignmentActions(controller, enableOnImport = true) { alignment?.recalibrate(it) }
        )
        if (setup.enabled) LyricAlwaysCalibrateItem(setup.alwaysCalibrate, controller::setAlwaysCalibrate)
    }
}

/** 自带逐词时间的歌词也校准；只在上面的开关打开时出现 */
@Composable
internal fun LyricAlwaysCalibrateItem(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    LyricSettingRow(
        title = stringResource(CoreCommonR.string.settings_lyric_always_calibrate),
        checked = checked,
        onCheckedChange = onCheckedChange
    ) {
        Text(
            stringResource(CoreCommonR.string.settings_lyric_always_calibrate_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun LyricWordAlignmentItem(
    setup: LyricAlignSetup,
    song: SongWordAlignment?,
    onEnabledChange: (Boolean) -> Unit,
    onAction: (WordAlignmentAction) -> Unit
) {
    val status = wordAlignmentStatus(setup, song)
    Box {
        LyricSettingRow(
            title = stringResource(CoreCommonR.string.settings_lyric_word_alignment),
            checked = setup.enabled,
            onCheckedChange = onEnabledChange,
            enabled = setup.supported
        ) {
            WordAlignmentStatusText(status, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
            WordAlignmentActions(status.actions, onAction)
        }
        // 贴着这一行的下边，出现和消失都不改变高度
        WordAlignmentProgress(
            progress = status.progress,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = LyricRowPadding)
                .padding(bottom = 6.dp)
        )
    }
}
