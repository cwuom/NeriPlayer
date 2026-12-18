package moe.ouom.neriplayer.core.player.service.presentation

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.sync.mapping.toSongItem

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import moe.ouom.neriplayer.data.model.settings.lyrics.BluetoothMetadataMode
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.service.PlaybackServicePlayerHost
import moe.ouom.neriplayer.core.player.service.PlayerManagerPlaybackServiceHostPort
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.ColorOsLyricTimeline
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.colorOsLyricPayload
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.core.player.ltw.toSongItem
import moe.ouom.neriplayer.data.ltw.playback.currentTrack
import moe.ouom.neriplayer.data.ltw.playback.expectedPositionMs
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.util.media.buildRemoteSongShareUrl

internal data class PlaybackServicePlaybackSnapshot(
    val song: SongItem?,
    val playerSongPresent: Boolean,
    val playerPositionMs: Long,
    val roomPositionMs: Long,
    val buffering: Boolean,
    val transportActive: Boolean,
    val enginePlaying: Boolean,
    val roomPlaying: Boolean,
    val playbackControlPlaying: Boolean,
    val audioRouteMuted: Boolean,
    val playbackSpeed: Float,
    val queue: List<SongItem> = emptyList(),
    val queueIndex: Int = -1,
)

internal data class PlaybackServiceMetadataInputs(
    val payload: ExternalBluetoothLyricPayload,
    val audioDeviceType: Int?,
    val forceSendLyrics: Boolean,
    val album: String? = null,
    val colorOsLyricsEnabled: Boolean = false,
    val colorOsLyricInfo: String? = null,
    /**
     * 「蓝牙外接设备翻译歌词」开关。
     *
     * payload 的翻译由多个歌词展示功能共用, 其他功能开着时也会带翻译,
     * 车机这边是否显示翻译由这个开关决定。
     */
    val bluetoothTranslationEnabled: Boolean = false,
    val bluetoothOutputConnected: Boolean = false,
)

internal data class PlaybackServiceTimerInputs(
    val state: SleepTimerState,
    val remaining: String,
)

/** 随机和循环的当前取值，[repeatMode] 取播放器的循环模式 */
internal data class PlaybackServiceModes(val shuffleEnabled: Boolean, val repeatMode: Int)

internal interface PlaybackServicePresentationSource {
    fun playback(): PlaybackServicePlaybackSnapshot
    fun metadata(): PlaybackServiceMetadataInputs
    fun bluetoothMetadataModes(): Flow<BluetoothMetadataMode> = emptyFlow()
    fun playbackModes(): Flow<PlaybackServiceModes> = emptyFlow()
    fun timer(): PlaybackServiceTimerInputs
    fun favoriteSongKeys(): Set<String>
    fun localPlaylistsReady(): Boolean
    fun isLocalSong(song: SongItem): Boolean
    fun shareUrl(song: SongItem): String?
    suspend fun setFloatingLyricsEnabled(enabled: Boolean)
}

internal class AndroidPlaybackServicePresentationSource(
    private val context: Context,
    private val playerHost: PlaybackServicePlayerHost = PlayerManagerPlaybackServiceHostPort,
) : PlaybackServicePresentationSource {
    private var cachedColorOsTimeline: ColorOsLyricTimeline? = null
    private var cachedColorOsIdentity: Triple<String?, String, String>? = null
    private var cachedColorOsLyricInfo: String? = null

    override fun playback(): PlaybackServicePlaybackSnapshot {
        val queue = playerHost.currentQueueSnapshot()
        return PlaybackServicePlaybackSnapshot(
            song = playbackSurfaceSong(),
            playerSongPresent = playerHost.currentSongFlow.value != null,
            playerPositionMs = playerHost.playbackPositionFlow.value,
            roomPositionMs = roomPositionMs(),
            buffering = playerHost.isTransportBuffering(),
            transportActive = playerHost.isTransportActive(),
            enginePlaying = playerHost.isPlayingFlow.value,
            roomPlaying = roomPlaying(),
            playbackControlPlaying = playerHost.playbackControlPlayingFlow.value,
            audioRouteMuted = playerHost.audioRouteMuteSuppressedFlow.value,
            playbackSpeed = playerHost.playbackSoundStateFlow.value.speed,
            queue = queue.playlist,
            queueIndex = queue.currentIndex,
        )
    }

    override fun bluetoothMetadataModes(): Flow<BluetoothMetadataMode> =
        PlayerDependencies.repositories.settingsRepo.bluetoothMetadataModeFlow

    override fun playbackModes(): Flow<PlaybackServiceModes> =
        combine(playerHost.shuffleModeFlow, playerHost.repeatModeFlow, ::PlaybackServiceModes)

    override fun metadata(): PlaybackServiceMetadataInputs = PlaybackServiceMetadataInputs(
        payload = playerHost.externalBluetoothLyricPayloadFlow.value,
        audioDeviceType = playerHost.currentAudioDeviceFlow.value?.type,
        forceSendLyrics = playerHost.dynamicIslandLyricsEnabled,
        album = metadataAlbum(),
        colorOsLyricsEnabled = playerHost.colorOsLockscreenLyricsEnabledFlow.value,
        colorOsLyricInfo = currentColorOsLyricInfo(),
        bluetoothTranslationEnabled = playerHost.externalBluetoothTranslationEnabled,
        bluetoothOutputConnected = playerHost.bluetoothOutputConnectedFlow.value,
    )

    private fun currentColorOsLyricInfo(): String? {
        if (!playerHost.colorOsLockscreenLyricsEnabledFlow.value) return null
        val song = playbackSurfaceSong()
        val timeline = playerHost.colorOsLyricTimelineFlow.value
        val identity = Triple(song?.stableKey(), song?.displayName().orEmpty(), song?.displayArtist().orEmpty())
        if (timeline !== cachedColorOsTimeline || identity != cachedColorOsIdentity) {
            cachedColorOsTimeline = timeline
            cachedColorOsIdentity = identity
            cachedColorOsLyricInfo = colorOsLyricPayload(timeline, identity.first, identity.second, identity.third, context.packageName)
        }
        return cachedColorOsLyricInfo
    }

    override fun timer(): PlaybackServiceTimerInputs = PlaybackServiceTimerInputs(
        state = playerHost.sleepTimerStateFlow.value,
        remaining = playerHost.formatSleepTimerRemainingForNotification(),
    )

    override fun favoriteSongKeys(): Set<String> {
        if (!playerHost.localPlaylistsReady) return emptySet()
        return buildSet {
            favoritePlaylistSongs().forEach { song ->
                add(song.stableKey())
                FavoritesPlaylist.toSyncableSongOrNull(song)?.let { add(it.stableKey()) }
            }
        }
    }

    override fun localPlaylistsReady(): Boolean = playerHost.localPlaylistsReady

    override fun isLocalSong(song: SongItem): Boolean = LocalSongSupport.isLocalSong(song, context)

    override fun shareUrl(song: SongItem): String? =
        buildRemoteSongShareUrl(song, playerHost.currentPlaylist)

    override suspend fun setFloatingLyricsEnabled(enabled: Boolean) {
        PlayerDependencies.repositories.settingsRepo.setFloatingLyricsEnabled(enabled)
    }

    private fun favoritePlaylistSongs(): List<SongItem> {
        val playlist = FavoritesPlaylist.firstOrNull(playerHost.playlistsFlow.value, context)
            ?: return emptyList()
        return playlist.songs
    }

    private fun playbackSurfaceSong(): SongItem? = playerHost.currentSongFlow.value ?: roomSong()

    private fun metadataAlbum(): String? = playbackSurfaceSong()?.displayAlbum(context)

    private fun roomSong(): SongItem? = roomTrack()?.toSongItem()

    private fun roomTrack() = currentRoom()?.currentTrack()

    private fun roomPlaying(): Boolean = roomPlaybackState() == "playing"

    private fun roomPlaybackState(): String? = currentRoom()?.let { it.playback.state }

    private fun roomPositionMs(): Long = currentRoom()?.let(::resolveListenTogetherMediaSessionPosition) ?: 0L

    private fun currentRoom(): ListenTogetherRoomState? =
        PlayerDependencies.listenTogether.roomState.value
}

internal fun resolveListenTogetherMediaSessionPosition(
    roomState: ListenTogetherRoomState,
    nowMs: Long = System.currentTimeMillis(),
): Long {
    val activeTrack = roomState.currentTrack()
    return roomState.playback.expectedPositionMs(
        nowMs = nowMs,
        durationMs = activeTrack?.durationMs ?: 0L,
    )
}
