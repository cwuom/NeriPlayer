package moe.ouom.neriplayer.core.player.audio.output

import moe.ouom.neriplayer.core.player.runtime.quality.PlaybackQualityPort

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.SongItem

private const val START_CHECK_INTERVAL_MS = 200L
private const val START_WAIT_LIMIT_MS = 60_000L

internal object PlayerManagerPlaybackQualityPort : PlaybackQualityPort {
    // 投送中由渲染器播放，音质刷新要重新投送；单测替换它来验证路由
    internal var activeCastRefresher: (SongItem) -> Boolean = { song -> PlayerManager.dlnaPlayback.tryRefreshActiveCast(song) }

    override fun currentAudioSource(): PlaybackAudioSource? =
        PlayerManager.currentPlaybackAudioInfoFlow.value?.source

    override fun forgetModChoice(): Boolean = PlayerManager.trafficAwarePlaybackQuality.forgetModChoice()

    override suspend fun persistPreferredQuality(source: PlaybackAudioSource, key: String) {
        if (source.hasFixedQuality) return
        if (source == PlaybackAudioSource.MOD) {
            currentRemoteSong()?.let { PlayerManager.trafficAwarePlaybackQuality.chooseForMod(it, key) }
            PlayerManager.playbackQualityOwner.scheduleRefresh(source, "mod_quality_changed")
            return
        }
        writerFor(source)(key)
    }

    private fun writerFor(source: PlaybackAudioSource): suspend (String) -> Unit {
        val repository = settingsRepo
        val writers: Map<PlaybackAudioSource, suspend (String) -> Unit> = mapOf(
            PlaybackAudioSource.NETEASE to repository::setAudioQuality,
            PlaybackAudioSource.BILIBILI to repository::setBiliAudioQuality,
            PlaybackAudioSource.YOUTUBE_MUSIC to repository::setYouTubeAudioQuality
        )
        return writers.getValue(source)
    }

    override suspend fun refreshCurrentSong(source: PlaybackAudioSource, reason: String) {
        withContext(Dispatchers.Main) {
            val waits = PlayerManager.playbackAttempt.isPendingMediaLoadActive()
            if (currentRefreshSongIfSource(source) == null || !startSettled()) return@withContext
            val song = currentRefreshSongIfSource(source) ?: return@withContext
            if (keepsModFile(source, song)) return@withContext
            if (activeCastRefresher(song)) return@withContext
            // 等到了头却没有放出来，比如一起听里转去等房主的音源，这时再取一次地址会放出试听片段
            if (waits && !isCurrentSongLoaded()) return@withContext
            refreshUrl(reason)
        }
    }

    private fun refreshUrl(reason: String) {
        val manager = PlayerManager
        val positionMs = manager.player.currentPosition.coerceAtLeast(0L)
        manager.refreshCurrentSongUrl(
            resumePositionMs = positionMs,
            allowFallback = true,
            reason = reason,
            bypassCooldown = true,
            fallbackSeekPositionMs = positionMs,
            // USB 重配置保留的恢复意图不能让音质刷新提前恢复播放
            resumePlaybackAfterRefresh = manager.player.playWhenReady || manager.player.isPlaying,
            resumedPlaybackCommandSource = manager.playbackAttempt.commandSource
        )
    }

    /**
     * 地址还没找到时播放器是停着的，位置也是 0，这时换音质会从头开始，还停着不放。
     * 所以等这次起播有了结果再换；等的时候又换了歌，新的起播自己就会用新音质
     */
    private suspend fun startSettled(): Boolean {
        val attempt = PlayerManager.playbackAttempt
        val requestToken = attempt.requestToken
        return withTimeoutOrNull(START_WAIT_LIMIT_MS) {
            while (attempt.isPendingMediaLoadActive() && attempt.requestToken == requestToken) delay(START_CHECK_INTERVAL_MS)
            attempt.requestToken == requestToken
        } == true
    }

    private fun isCurrentSongLoaded(): Boolean =
        PlayerManager.playbackAttempt.let { it.loadedMediaRequestToken == it.requestToken }

    /** 给这个模组单独选过音质的，应用的音质设置变了也还是同一个文件 */
    private fun keepsModFile(source: PlaybackAudioSource, song: SongItem): Boolean =
        source == PlaybackAudioSource.MOD && song.isModSong() &&
            PlayerManager.currentPlaybackCacheKeyForRecovery() == PlayerManager.computeCacheKey(song)

    private fun currentRefreshSongIfSource(source: PlaybackAudioSource): SongItem? =
        if (currentAudioSource() == source) currentRemoteSong() else null

    private fun currentRemoteSong(): SongItem? {
        val song = PlayerManager.currentSongFlow.value ?: return null
        return remoteSongOrNull(song)
    }

    private fun remoteSongOrNull(song: SongItem): SongItem? =
        if (PlayerManager.isLocalSong(song)) null else song
}
