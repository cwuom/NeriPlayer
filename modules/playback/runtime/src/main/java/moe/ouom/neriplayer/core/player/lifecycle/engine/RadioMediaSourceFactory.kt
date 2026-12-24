@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lifecycle.engine

import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import moe.ouom.neriplayer.data.model.server.ServerRadioRef

/**
 * 电台不经过播放缓存
 *
 * HLS 电台的清单地址不变、内容一直在更新，读到缓存里的旧清单就会停在旧的一段
 */
internal class RadioMediaSourceFactory(
    private val cached: MediaSource.Factory,
    private val live: MediaSource.Factory
) : MediaSource.Factory {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
        // 媒体 ID 的最后一段是歌曲自己的地址，见 PlaybackMediaItemFactory
        (if (ServerRadioRef.isMediaUri(mediaItem.mediaId.substringAfterLast('|'))) live else cached).createMediaSource(mediaItem)

    override fun getSupportedTypes(): IntArray = cached.supportedTypes

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory = apply {
        cached.setDrmSessionManagerProvider(provider)
        live.setDrmSessionManagerProvider(provider)
    }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory = apply {
        cached.setLoadErrorHandlingPolicy(policy)
        live.setLoadErrorHandlingPolicy(policy)
    }
}
