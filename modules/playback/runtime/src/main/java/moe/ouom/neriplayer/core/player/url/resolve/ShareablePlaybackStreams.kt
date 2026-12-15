@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import moe.ouom.neriplayer.core.player.ltw.toListenTogetherTrackOrNull
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.data.ltw.mapping.MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES
import moe.ouom.neriplayer.data.ltw.mapping.trustedListenTogetherStreamUrls
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.player.url.lanPlayableStreamUrls

internal class ShareablePlaybackStreams(
    private val netease: NeteasePlaybackUrls,
    private val bili: BiliPlaybackUrls,
    private val youtube: YouTubePlaybackUrls
) {
    internal suspend fun resolveShareableListenTogetherStreamUrls(
        song: SongItem,
        progressiveRelay: Boolean = false,
        firstQualityOnly: Boolean = false,
        forceRefresh: Boolean = false,
        youtubeRecovery: YouTubePlaybackRecoveryStrategy? = null,
    ): ShareableListenTogetherStreamResolution {
        val track = song.toListenTogetherTrackOrNull()
            ?: return ShareableListenTogetherStreamResolution(emptyList(), isPreviewOnly = false)
        val resolution = when {
            PlaybackMediaItemFactory.isYouTubeSource(song) -> youtube.resolveYouTubeListenTogetherShareableStreams(song, progressiveRelay, firstQualityOnly, forceRefresh, youtubeRecovery)
            PlaybackMediaItemFactory.isBiliSource(song) -> bili.resolveBiliListenTogetherShareableStreams(song)
            else -> netease.resolveNeteaseListenTogetherShareableStreams(song, firstQualityOnly)
        }
        val trustedUrls = if (progressiveRelay) {
            lanPlayableStreamUrls(track.channelId, resolution.streamUrls)
        } else trustedListenTogetherStreamUrls(
            channelId = track.channelId,
            streamUrls = resolution.streamUrls,
            maxCount = MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES
        )
        return ShareableListenTogetherStreamResolution(
            streamUrls = trustedUrls,
            isPreviewOnly = resolution.isPreviewOnly && trustedUrls.isEmpty()
        )
    }
}
