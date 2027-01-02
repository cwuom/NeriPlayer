@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.insight.PlayerManagerPlayingMediaPort
import moe.ouom.neriplayer.core.player.insight.PlayingAudioLookup
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.FetchedAudio
import moe.ouom.neriplayer.core.player.lyrics.align.playingFetcher
import moe.ouom.neriplayer.core.player.prefetch.isOnFreeNetwork
import moe.ouom.neriplayer.core.player.prepare.PrepareConditions
import moe.ouom.neriplayer.core.player.prepare.SongPreparation
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.spatial.sink.NativePlacement
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

/** 从播放器里看正在放的和接着要放的 */
internal class PlayerManagerSpatialFollowPort(
    private val context: Context,
    private val store: SpatialMapStore,
    private val spatialModel: SpatialModel,
    private val systemPlays: Flow<Boolean>
) : SpatialFollowPort {
    private val audio = PlayingAudioLookup(PlayerManagerPlayingMediaPort)
    private val fetcher = playingFetcher(context, FETCHED_DIRECTORY)
    private val conditions = PrepareConditions(context)

    /** 现在铺开的歌；同一首换了音源也算换了 */
    val songs: Flow<SongItem?>
        get() = combine(PlayerManagerSpatialPort.usedFlow(systemPlays), PlayerManager.currentSongFlow, PlayerManager.currentMediaUrlFlow) { used, song, url ->
            song.takeIf { used } to url
        }.distinctUntilChanged { old, new -> old.first?.stableKey() == new.first?.stableKey() && old.second == new.second }.map { it.first }

    override val isPlaying: Flow<Boolean> get() = PlayerManager.isPlayingFlow

    override val next: Flow<SongItem?>
        get() = combine(
            PlayerManager.currentQueueFlow, PlayerManager.currentSongFlow, PlayerManager.repeatModeFlow, PlayerManager.shuffleModeFlow
        ) { queue, _, repeatMode, shuffled ->
            PlayerQueueNavigationOwner.prefetchNextIndex(queue.size, PlayerManager.currentIndex, repeatMode, shuffled, queueSkipsIn(queue))
                ?.let(queue::getOrNull)
        }.distinctUntilChanged { old, new -> old?.stableKey() == new?.stableKey() }

    override suspend fun source(song: SongItem): SpatialSource? {
        val playing = playing(song) ?: return null
        val recording = playing.identity()
        val ready = audio.find(song)?.ready?.takeIf { it.isOf(playing) }
        // 找音频的时候可能正好换了音源，两边对不上就下次再看
        return if (playing(song) == playing) SpatialSource(recording, ready) else null
    }

    private suspend fun playing(song: SongItem): PlayingRecording? = withContext(Dispatchers.Main.immediate) {
        // 刚切歌时，播放器里可能还是上一首；试听片段不带歌名
        val item = PlayerManager.player.currentMediaItem?.localConfiguration?.tag as? PlayingRecording
        item?.takeIf { it.song == null || it.song == song.stableKey() }
    }

    private fun TrackAudio.isOf(playing: PlayingRecording): Boolean =
        if (this is TrackAudio.Local) playing.localUrl == uri else playing.localUrl == null

    override fun lengthMs(song: SongItem): Long = PlayerManager.playbackDurationFlow.value.takeIf { it > 0L } ?: song.durationMs

    override suspend fun fetch(song: SongItem): FetchedAudio? {
        val key = withContext(Dispatchers.Main.immediate) { PlayerManager.currentPlaybackCacheKeyForRecovery() } ?: return null
        return fetcher.fetch(song, playingKey = key, permitted = context::isOnFreeNetwork)
    }

    override suspend fun isWide(recording: String): Boolean? {
        val map = store.read(recording) ?: return null
        return NativePlacement.isWide(map).also { if (it == null) store.forget(recording) }
    }

    override suspend fun awaitCool() = conditions.awaitCool()

    override suspend fun model(): ByteArray {
        while (true) {
            spatialModel.load()?.let { return it }
            // 有人点了重试，或者过一阵再下
            withTimeoutOrNull(SpatialModel.PAUSE_MS) { spatialModel.state.first { it == SpatialModelState.READY } }
        }
    }

    override suspend fun prepareAhead(song: SongItem) = SongPreparation.placeAhead(context, song)

    private companion object {
        const val FETCHED_DIRECTORY = "spatial-playing-audio"
    }
}
