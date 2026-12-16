package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.resolveBiliSong
import moe.ouom.neriplayer.platform.netease.api.playback.parser.NeteasePlaybackResponseParser
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource

private const val PROGRESS_INTERVAL_MS = 100L

/** 试听只为认歌，用标准音质，起播更快也更省流量 */
private const val NETEASE_PREVIEW_LEVEL = "standard"
private const val BILI_PREVIEW_QUALITY = "medium"

internal class AppImportPreviewEngine(private val application: Application) : ImportPreviewEngine {
    override val blocked: Boolean
        get() = AppContainer.listenTogetherSessionManager.sessionState.value.roomId != null

    override val mainPlaying: StateFlow<Boolean> get() = PlayerManager.playWhenReadyFlow

    override fun pauseMain() = PlayerManager.pause()

    override fun resumeMain() = PlayerManager.play()

    override suspend fun resolveUrl(candidate: ImportMatchCandidate): String? = withContext(Dispatchers.IO) {
        when (candidate.source) {
            ImportMatchSource.NETEASE -> neteaseUrl(candidate)
            ImportMatchSource.BILIBILI -> biliUrl(candidate)
        }
    }

    private fun neteaseUrl(candidate: ImportMatchCandidate): String? {
        val song = candidate.song
        val response = AppContainer.neteaseClient.getSongDownloadUrl(song.id, level = NETEASE_PREVIEW_LEVEL)
        val result = NeteasePlaybackResponseParser.parsePlayback(response, song.durationMs)
        return (result as? NeteasePlaybackResponseParser.PlaybackResult.Success)?.url
            ?.replaceFirst("http://", "https://")
    }

    private suspend fun biliUrl(candidate: ImportMatchCandidate): String? {
        val video = resolveBiliSong(candidate.song, AppContainer.biliClient) ?: return null
        return AppContainer.biliPlaybackRepository
            .getBestPlayableAudio(video.videoInfo.bvid, video.cid, BILI_PREVIEW_QUALITY)
            ?.url
    }

    @OptIn(UnstableApi::class)
    override suspend fun play(
        url: String,
        onProgress: (fraction: Float) -> Unit
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        // B 站的流要带来源和登录信息才给读，沿用播放器那套请求头
        val http = ConditionalHttpDataSourceFactory(
            OkHttpDataSource.Factory(AppContainer.sharedOkHttpClient),
            AppContainer.biliCookieRepo,
            AppContainer.youtubeAuthRepo,
            AppContainer.trafficStatsRepo
        )
        val player = ExoPlayer.Builder(application)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .setAudioAttributes(previewAudioAttributes(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        try {
            val finished = CompletableDeferred<Boolean>()
            player.addListener(PreviewListener(finished))
            player.setMediaItem(MediaItem.fromUri(url))
            player.prepare()
            player.play()
            while (!finished.isCompleted) {
                val duration = player.duration
                if (player.isPlaying && duration > 0L) {
                    onProgress((player.currentPosition.toFloat() / duration).coerceIn(0f, 1f))
                }
                delay(PROGRESS_INTERVAL_MS)
            }
            finished.await()
        } finally {
            player.release()
            http.close()
        }
    }

    private fun previewAudioAttributes() = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()
}

/** 播完是 true；这个播放器不会自己暂停，中途停下只可能是拔耳机或者失去音频焦点 */
private class PreviewListener(private val finished: CompletableDeferred<Boolean>) : Player.Listener {
    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) finished.complete(true)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) finished.complete(false)
    }

    override fun onPlayerError(error: PlaybackException) {
        finished.completeExceptionally(error)
    }
}
