package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import moe.ouom.neriplayer.data.model.playback.PreferredQualityKeys
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueDisplayState
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.DefaultNowPlayingLyricsStages
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.NowPlayingLyricsStages

/**
 * 播放页和歌词页读写播放状态的入口
 * 正常使用时直接转发 PlayerManager, 首次引导的实机预览换成示例歌曲, 不碰真实播放和队列
 */
@Stable
internal interface NowPlayingPlaybackSource {
    val currentSongFlow: StateFlow<SongItem?>
    val isPlayingFlow: StateFlow<Boolean>
    val playbackControlPlayingFlow: StateFlow<Boolean>
    val audioRouteMuteSuppressedFlow: StateFlow<Boolean>
    val usbExclusivePlaybackPreparingFlow: StateFlow<Boolean>
    val shuffleModeFlow: StateFlow<Boolean>
    val repeatModeFlow: StateFlow<Int>
    val heartbeatModeFlow: StateFlow<Int>
    val playbackDurationFlow: StateFlow<Long>
    val playbackPositionFlow: StateFlow<Long>
    val currentPlaybackAudioInfoFlow: StateFlow<PlaybackAudioInfo?>
    val preferredQualityKeys: StateFlow<PreferredQualityKeys>
    val playbackSoundStateFlow: StateFlow<PlaybackSoundState>
    val lyricsPreferenceRevisionFlow: StateFlow<Long>
    val currentQueueFlow: StateFlow<List<SongItem>>
    val currentQueueDisplayRevisionFlow: StateFlow<Long>
    val currentMediaUrlFlow: StateFlow<String?>
    val playlistsFlow: StateFlow<List<LocalPlaylist>>
    val localPlaylistsReadyFlow: StateFlow<Boolean>
    val sleepTimerStateFlow: StateFlow<SleepTimerState>
    val preferWordTimedLyrics: Boolean
    val defaultLyricSource: LyricSourcePreference
    val lyricsStages: NowPlayingLyricsStages

    /** 队列, 定时, 音量, 加歌单, 评论和更多操作都会改动真实数据, 预览里整体关闭 */
    val secondaryActionsEnabled: Boolean

    fun currentQueueDisplaySnapshot(): PlayerQueueDisplayState
    fun isBiliCcSubtitleLyricsActive(song: SongItem?): Boolean
    fun togglePlayPause()

    /** 离 [song] 有 [distance] 首的地方真的有歌，正数往后。没有时封面拖不过去 */
    fun hasSongBeside(song: SongItem, distance: Int): Boolean
    fun next()
    fun previous()
    fun setShuffle(enabled: Boolean)
    fun cycleRepeatMode()

    /** 随机和循环一起换，不用变的传 null。[repeatMode] 取 Player.REPEAT_MODE_* */
    fun setModes(repeatMode: Int?, shuffleEnabled: Boolean?)
    fun setHeartbeatEnabled(enabled: Boolean)
    fun seekTo(positionMs: Long)
    fun toggleCurrentFavorite()
    fun addCurrentToPlaylist(playlistId: Long)
    fun changeCurrentPlaybackQuality(optionKey: String)
}

internal object PlayerManagerNowPlayingPlaybackSource : NowPlayingPlaybackSource {
    override val currentSongFlow get() = PlayerManager.currentSongFlow
    override val isPlayingFlow get() = PlayerManager.isPlayingFlow
    override val playbackControlPlayingFlow get() = PlayerManager.playbackControlPlayingFlow
    override val audioRouteMuteSuppressedFlow get() = PlayerManager.audioRouteMuteSuppressedFlow
    override val usbExclusivePlaybackPreparingFlow get() = PlayerManager.usbExclusivePlaybackPreparingFlow
    override val shuffleModeFlow get() = PlayerManager.shuffleModeFlow
    override val repeatModeFlow get() = PlayerManager.repeatModeFlow
    override val heartbeatModeFlow get() = PlayerManager.heartbeatModeFlow
    override val playbackDurationFlow get() = PlayerManager.playbackDurationFlow
    override val playbackPositionFlow get() = PlayerManager.playbackPositionFlow
    override val currentPlaybackAudioInfoFlow get() = PlayerManager.currentPlaybackAudioInfoFlow
    override val preferredQualityKeys get() = PlayerManager.preferredQualityKeys
    override val playbackSoundStateFlow get() = PlayerManager.playbackSoundStateFlow
    override val lyricsPreferenceRevisionFlow get() = PlayerManager.lyricsPreferenceRevisionFlow
    override val currentQueueFlow get() = PlayerManager.currentQueueFlow
    override val currentQueueDisplayRevisionFlow get() = PlayerManager.currentQueueDisplayRevisionFlow
    override val currentMediaUrlFlow get() = PlayerManager.currentMediaUrlFlow
    override val playlistsFlow get() = PlayerManager.playlistsFlow
    override val localPlaylistsReadyFlow get() = PlayerManager.localPlaylistsReadyFlow

    // 定时器管理器会被整体替换, 每次都取当前实例的状态
    override val sleepTimerStateFlow get() = PlayerManager.sleepTimerManager.timerState
    override val preferWordTimedLyrics get() = PlayerManager.preferWordTimedLyrics
    override val defaultLyricSource get() = PlayerManager.defaultLyricSource
    override val lyricsStages get() = DefaultNowPlayingLyricsStages
    override val secondaryActionsEnabled get() = true

    override fun currentQueueDisplaySnapshot() = PlayerManager.currentQueueDisplaySnapshot()
    override fun isBiliCcSubtitleLyricsActive(song: SongItem?) = PlayerManager.isBiliCcSubtitleLyricsActive(song)
    override fun togglePlayPause() = PlayerManager.togglePlayPause()
    override fun hasSongBeside(song: SongItem, distance: Int) = PlayerScriptPort.hasSongBeside(song, distance)
    override fun next() = PlayerManager.next()
    override fun previous() = PlayerManager.previous()
    override fun setShuffle(enabled: Boolean) = PlayerManager.setShuffle(enabled)
    override fun cycleRepeatMode() = PlayerManager.cycleRepeatMode()
    override fun setModes(repeatMode: Int?, shuffleEnabled: Boolean?) = PlayerScriptPort.setModes(repeatMode, shuffleEnabled)
    override fun setHeartbeatEnabled(enabled: Boolean) =
        PlayerManager.setHeartbeatMode(if (enabled) HeartbeatMode.ON else HeartbeatMode.OFF)
    override fun seekTo(positionMs: Long) = PlayerManager.seekTo(positionMs)
    override fun toggleCurrentFavorite() = PlayerManager.toggleCurrentFavorite()
    override fun addCurrentToPlaylist(playlistId: Long) = PlayerManager.addCurrentToPlaylist(playlistId)
    override fun changeCurrentPlaybackQuality(optionKey: String) = PlayerManager.changeCurrentPlaybackQuality(optionKey)
}

internal val LocalNowPlayingPlaybackSource =
    staticCompositionLocalOf<NowPlayingPlaybackSource> { PlayerManagerNowPlayingPlaybackSource }

// 两个页面的转场有重叠，宿主只订阅一份，进度值仍由歌词行和进度条各自读取
internal class NowPlayingPagePlayback(
    val source: NowPlayingPlaybackSource,
    val currentSong: State<SongItem?>,
    val isPlaying: State<Boolean>,
    val controlPlaying: State<Boolean>,
    val routeMuted: State<Boolean>,
    val usbPreparing: State<Boolean>,
    val sound: State<PlaybackSoundState>,
    val sleepTimer: State<SleepTimerState>,
    val position: State<Long>,
    val marquee: State<Boolean>,
    val controlLayout: State<PlaybackControlLayoutPreferences>
)

internal val LocalNowPlayingPagePlayback = staticCompositionLocalOf<NowPlayingPagePlayback?> { null }

@Composable
internal fun rememberNowPlayingPagePlayback(source: NowPlayingPlaybackSource): NowPlayingPagePlayback {
    LocalNowPlayingPagePlayback.current?.takeIf { it.source === source }?.let { return it }
    val settings = remember { AppContainer.settingsRepo }
    val song = source.currentSongFlow.collectAsStateWithLifecycle()
    val playing = source.isPlayingFlow.collectAsStateWithLifecycle()
    val controlPlaying = source.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    val routeMuted = source.audioRouteMuteSuppressedFlow.collectAsStateWithLifecycle()
    val usbPreparing = source.usbExclusivePlaybackPreparingFlow.collectAsStateWithLifecycle()
    val sound = source.playbackSoundStateFlow.collectAsStateWithLifecycle()
    val sleepTimer = source.sleepTimerStateFlow.collectAsStateWithLifecycle()
    val position = source.playbackPositionFlow.collectAsStateWithLifecycle()
    val marquee = settings.nowPlayingSongTitleMarqueeEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val layout = settings.playbackControlLayoutPreferencesFlow
        .collectAsStateWithLifecycle(initialValue = settings.defaultPlaybackControlLayoutPreferences)
    return remember(source) {
        NowPlayingPagePlayback(
            source, song, playing, controlPlaying, routeMuted, usbPreparing, sound, sleepTimer,
            position, marquee, layout
        )
    }
}

@Composable
internal fun StateFlow<Long>.collectPlaybackPosition(): State<Long> {
    val page = LocalNowPlayingPagePlayback.current
    return if (page != null && page.source.playbackPositionFlow === this) page.position
    else collectAsStateWithLifecycle()
}

@Composable
internal fun NowPlayingPlaybackSource.collectPlaybackRequested(): State<Boolean> {
    val page = LocalNowPlayingPagePlayback.current
    return if (page != null && page.source === this) page.controlPlaying
    else playbackControlPlayingFlow.collectAsStateWithLifecycle()
}
