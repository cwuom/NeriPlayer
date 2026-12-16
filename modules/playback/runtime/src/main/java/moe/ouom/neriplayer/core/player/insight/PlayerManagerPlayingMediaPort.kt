@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import androidx.media3.datasource.cache.Cache
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.metadata.readStoredLyrics
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

internal object PlayerManagerPlayingMediaPort : PlayingMediaPort {
    override fun currentSong(): SongItem? = PlayerManager.currentSongFlow.value

    override fun mediaUrl(): String? = PlayerManager.currentMediaUrlFlow.value

    override fun cacheKey(): String? = PlayerManager.currentPlaybackCacheKeyForRecovery()

    override fun cache(): Cache? = PlayerManager.cache

    override val isPlaying: Flow<Boolean> get() = PlayerManager.isPlayingFlow

    override fun durationMs(): Long = PlayerManager.playbackDurationFlow.value

    override suspend fun isCacheUnsafe(cacheKey: String): Boolean =
        PlayerManager.playbackCacheDescriptors.loadPlaybackCacheKeySafety(cacheKey)

    override suspend fun lyrics(song: SongItem): List<LyricEntry> = PlayerManager.getLyrics(song)

    override suspend fun storedLyrics(song: SongItem): List<LyricEntry> =
        PlayerManager.getCachedOriginalLyrics(song)
            ?: readStoredLyrics(song, PlayerManager.application, PlayerManager.lyricsCaches.netease)
}
