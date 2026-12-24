package moe.ouom.neriplayer.ui.screen.nowplaying.toolbar

import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPagePlayback
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.rememberShareSongAction
import moe.ouom.neriplayer.ui.screen.nowplaying.PlaybackOutputIcon
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsGroup
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.MoreOptionsItem
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberNowPlayingAudioOutput
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberPlaybackRoomActive
import moe.ouom.neriplayer.ui.screen.nowplaying.nowPlayingToolbarElement
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.MicExternalOn
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeToolbarButton

internal val PlaybackToolbarItem.titleRes: Int
    get() = when (this) {
        PlaybackToolbarItem.QUEUE -> CoreCommonR.string.playlist_queue
        PlaybackToolbarItem.TIMER -> CoreCommonR.string.sleep_timer_title
        PlaybackToolbarItem.OUTPUT -> CoreCommonR.string.cd_audio_device
        PlaybackToolbarItem.KARAOKE -> CoreCommonR.string.karaoke_title
        PlaybackToolbarItem.ADD -> CoreCommonR.string.playlist_add_to
        PlaybackToolbarItem.SHARE -> CoreCommonR.string.toolbar_share_song
        PlaybackToolbarItem.LYRICS -> CoreCommonR.string.lyrics_title
        PlaybackToolbarItem.SPEED -> AppR.string.audio_effects_tab_speed
        PlaybackToolbarItem.AUDIO_EFFECTS -> AppR.string.audio_effects_tab_presets
    }

internal val PlaybackToolbarItem.icon: ImageVector
    get() = when (this) {
        PlaybackToolbarItem.QUEUE -> Icons.AutoMirrored.Outlined.QueueMusic
        PlaybackToolbarItem.TIMER -> Icons.Outlined.Timer
        PlaybackToolbarItem.OUTPUT -> Icons.AutoMirrored.Outlined.VolumeUp
        PlaybackToolbarItem.KARAOKE -> Icons.Outlined.MicExternalOn
        PlaybackToolbarItem.ADD -> Icons.AutoMirrored.Outlined.PlaylistAdd
        PlaybackToolbarItem.SHARE -> Icons.Outlined.Share
        PlaybackToolbarItem.LYRICS -> Icons.Outlined.Lyrics
        PlaybackToolbarItem.SPEED -> Icons.Outlined.Speed
        PlaybackToolbarItem.AUDIO_EFFECTS -> Icons.Outlined.GraphicEq
    }

/**
 * [onLyrics] 为空表示歌词已经一直显示在旁边，工具栏不再放歌词按钮。
 * [previewNotice] 只在引导的示例播放页里有值：除了切换歌词，其余按钮都改为说明用途，不执行真实操作。
 */
internal class PlaybackToolbarActions(
    items: List<PlaybackToolbarItem>,
    private val previewNotice: ((Int) -> Unit)?,
    val sleepTimerActive: () -> Boolean,
    val onQueue: () -> Unit,
    val onSleepTimer: () -> Unit,
    val onVolume: () -> Unit,
    val onAddToPlaylist: () -> Unit,
    val onShare: () -> Unit,
    val onHiddenKaraokePanel: () -> Unit,
    private val onAudioPanel: (PlaybackAudioPanel) -> Unit,
    val onLyrics: (() -> Unit)?,
    val lyricsShown: Boolean = false,
    private val capacity: MutableIntState = mutableIntStateOf(Int.MAX_VALUE)
) {
    private val configured = if (onLyrics == null) items - PlaybackToolbarItem.LYRICS else items
    val items get() = if (configured.size <= capacity.intValue) configured else configured.take(capacity.intValue)
    val enabled: Boolean get() = previewNotice == null

    /** 折叠到「更多」时保留配置顺序，宽度恢复后自动显示。 */
    @Composable
    fun FitToWidth(width: Dp) {
        val slots = (width / 32.dp).toInt().coerceAtLeast(1)
        SideEffect { capacity.intValue = slots }
    }

    fun action(item: PlaybackToolbarItem): () -> Unit {
        if (previewNotice != null && item != PlaybackToolbarItem.LYRICS) return { previewNotice(item.titleRes) }
        return realAction(item)
    }

    private fun realAction(item: PlaybackToolbarItem): () -> Unit = when (item) {
        PlaybackToolbarItem.QUEUE -> onQueue
        PlaybackToolbarItem.TIMER -> onSleepTimer
        PlaybackToolbarItem.OUTPUT -> onVolume
        PlaybackToolbarItem.ADD -> onAddToPlaylist
        PlaybackToolbarItem.SHARE -> onShare
        PlaybackToolbarItem.KARAOKE -> onHiddenKaraokePanel
        PlaybackToolbarItem.SPEED -> ({ onAudioPanel(PlaybackAudioPanel.SPEED) })
        PlaybackToolbarItem.AUDIO_EFFECTS -> ({ onAudioPanel(PlaybackAudioPanel.EFFECTS) })
        PlaybackToolbarItem.LYRICS -> onLyrics ?: {}
    }

    /** 工具栏没有位置显示时，让更多菜单列出全部操作 */
    fun withoutItems() = PlaybackToolbarActions(
        emptyList(), previewNotice, sleepTimerActive, onQueue, onSleepTimer, onVolume, onAddToPlaylist, onShare,
        onHiddenKaraokePanel, onAudioPanel, onLyrics, lyricsShown
    )
}

@Composable
internal fun rememberPlaybackToolbarActions(
    items: List<PlaybackToolbarItem>,
    playback: NowPlayingPagePlayback,
    snackbar: SnackbarHostState,
    previewNotice: ((Int) -> Unit)?,
    onQueue: () -> Unit,
    onSleepTimer: () -> Unit,
    onVolume: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onLyrics: (() -> Unit)?,
    lyricsShown: Boolean
) = PlaybackToolbarActions(
    items = items,
    previewNotice = previewNotice,
    sleepTimerActive = { playback.sleepTimer.value.isActive },
    onQueue = onQueue,
    onSleepTimer = onSleepTimer,
    onVolume = onVolume,
    onAddToPlaylist = onAddToPlaylist,
    onShare = rememberShareSongAction(playback.currentSong.value, { playback.source.currentQueueFlow.value }, snackbar),
    onHiddenKaraokePanel = rememberHiddenKaraokePanel(),
    onAudioPanel = rememberPlaybackAudioPanel(playback.sound.value, previewNotice == null),
    capacity = remember { mutableIntStateOf(Int.MAX_VALUE) },
    onLyrics = onLyrics,
    lyricsShown = lyricsShown
)

// 面板由播放页持有。关闭「更多」后，隐藏的卡拉 OK 按钮会离开组合。
@Composable
private fun rememberHiddenKaraokePanel(): () -> Unit {
    var open by rememberSaveable { mutableStateOf(false) }
    if (open) {
        Karaoke.controllerOrNull()?.let { controller ->
            val state by controller.state.collectAsStateWithLifecycle()
            KaraokeSheet(controller, state) { open = false }
        }
    }
    return { open = true }
}

/** 分享、歌词和睡眠定时器在「更多」里各有固定位置，其余收起的按钮列在这里。 */
private val ToolbarItemsWithOwnEntry =
    setOf(PlaybackToolbarItem.SHARE, PlaybackToolbarItem.LYRICS, PlaybackToolbarItem.TIMER)

/** 睡眠定时器没放在工具栏上时，和其他常用操作并排显示。 */
@Composable
internal fun HiddenSleepTimerAction(actions: PlaybackToolbarActions, dismiss: (() -> Unit) -> Unit) {
    if (PlaybackToolbarItem.TIMER in actions.items) return
    MoreOptionsItem(
        title = stringResource(
            if (actions.sleepTimerActive()) CoreCommonR.string.sleep_timer_running
            else CoreCommonR.string.sleep_timer_title
        ),
        icon = PlaybackToolbarItem.TIMER.icon,
        enabled = actions.enabled,
        highlighted = actions.sleepTimerActive(),
        onClick = { dismiss(actions.onSleepTimer) }
    )
}

/** Actions taken off the bar stay reachable from the options panel, as labelled rows like the rest of it. */
@Composable
internal fun HiddenPlaybackToolbar(actions: PlaybackToolbarActions, dismiss: (() -> Unit) -> Unit) {
    val hidden = PlaybackToolbarItem.entries - ToolbarItemsWithOwnEntry - actions.items.toSet()
    if (hidden.isEmpty()) return
    MoreOptionsGroup {
        hidden.forEach { item ->
            MoreOptionsItem(
                title = stringResource(item.titleRes),
                icon = item.icon,
                enabled = actions.enabled,
                onClick = { dismiss(actions.action(item)) }
            )
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun RowScope.PlaybackToolbarButtons(
    actions: PlaybackToolbarActions,
    iconSize: Dp,
    activeColor: Color,
    normalColor: Color,
    equalWidth: Boolean = false,
    sharedScope: SharedTransitionScope? = null,
    visibility: AnimatedVisibilityScope? = null
) {
    val slot = if (equalWidth) Modifier.weight(1f) else Modifier
    actions.items.forEach { item ->
        key(item) {
            val modifier = slot.nowPlayingToolbarElement("btn_" + item.id, sharedScope, visibility)
            // 卡拉 OK 按钮自己会开关人声分离，示例播放页只借用它的图标
            if (item == PlaybackToolbarItem.KARAOKE && actions.enabled) {
                KaraokeToolbarButton(iconSize, activeColor, normalColor, modifier)
            } else {
                HapticIconButton(onClick = actions.action(item), modifier = modifier) {
                    PlaybackToolbarIcon(item, iconSize, actions, activeColor, normalColor)
                }
            }
        }
    }
}

@Composable
private fun PlaybackToolbarIcon(
    item: PlaybackToolbarItem,
    size: Dp,
    actions: PlaybackToolbarActions,
    activeColor: Color,
    normalColor: Color
) {
    if (item == PlaybackToolbarItem.OUTPUT) {
        val output = rememberNowPlayingAudioOutput()
        PlaybackOutputIcon(
            roomActive = rememberPlaybackRoomActive(),
            device = output.device,
            modifier = Modifier.size(size),
            tint = if (output.isCastingActive) activeColor else normalColor
        )
    } else {
        // 倒计时每秒刷新，图标只关心定时器有没有开着
        val active by remember(actions.sleepTimerActive) { derivedStateOf { actions.sleepTimerActive() } }
        val running = item == PlaybackToolbarItem.TIMER && active
        Icon(
            item.icon,
            stringResource(
                when {
                    running -> CoreCommonR.string.sleep_timer_running
                    item == PlaybackToolbarItem.TIMER -> CoreCommonR.string.sleep_timer_short
                    else -> item.titleRes
                }
            ),
            Modifier.size(size),
            tint = if (running || item == PlaybackToolbarItem.LYRICS && actions.lyricsShown) activeColor else normalColor
        )
    }
}
