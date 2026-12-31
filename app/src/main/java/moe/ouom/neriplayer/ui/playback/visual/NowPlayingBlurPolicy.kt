package moe.ouom.neriplayer.ui.playback.visual

import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.queue.policy.QueueSkips
import moe.ouom.neriplayer.data.identity.playbackVisualKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.SongIdentityLookup
import moe.ouom.neriplayer.util.media.isRemoteImageSource

/**
 * 封面模糊是 Coil + 框架 RenderScript 位图模糊，不依赖 Android 12 的 RenderEffect，minSdk 28 起都可用；
 * 保留这一处可用性开关，模糊实现将来不可用时只改这里。
 */
internal fun isNowPlayingCoverBlurSupported(): Boolean = true

internal fun hasNowPlayingCoverBlur(
    blurAvailable: Boolean,
    blurEnabled: Boolean,
    requestedCoverUrl: String?,
    retainedCoverUrl: String?
): Boolean = blurAvailable && blurEnabled &&
    (!requestedCoverUrl.isNullOrBlank() || !retainedCoverUrl.isNullOrBlank())

internal fun currentNowPlayingBlurCoverUrl(coverUrl: String?): String? =
    coverUrl?.takeUnless(String::isBlank)

internal data class NowPlayingCoverAssetRefresh(
    val foregroundToken: Int,
    val rootGeneration: Long
) {
    /**
     * 本地封面可能在切到别的应用时被改掉，回到前台要重新读；
     * 网络封面同一个地址内容不变，跟着前台次数换键只会让每次切回来都重新解码、模糊
     */
    fun key(coverUrl: String?, songRevision: Long): Int {
        var result = if (isRemoteImageSource(coverUrl)) 0 else foregroundToken
        result = 31 * result + rootGeneration.hashCode()
        return 31 * result + songRevision.hashCode()
    }
}

internal fun nowPlayingBlurNeighborSongs(
    queue: List<SongItem>,
    currentSong: SongItem?,
    coverUrl: String?,
    job: Job? = null,
    skips: QueueSkips = queueSkipsIn(queue)
): List<SongItem> {
    if (currentSong == null || !isRemoteImageSource(coverUrl)) return emptyList()
    val currentIndex = SongIdentityLookup.forSong(currentSong).firstIndexIn(queue, job)
    if (currentIndex < 0) return emptyList()
    return listOfNotNull(
        (currentIndex - 1 downTo 0).firstOrNull { !skips(it) },
        (currentIndex + 1..queue.lastIndex).firstOrNull { !skips(it) }
    ).map(queue::get)
}

internal fun nowPlayingBlurNeighborCover(
    currentCover: NowPlayingOverlayCover,
    song: SongItem,
    coverUrl: String?,
    songRevision: Long
): NowPlayingOverlayCover = NowPlayingOverlayCover(
    url = coverUrl,
    songKey = song.playbackVisualKey(),
    song = song,
    assetRefreshKey = currentCover.assetRefresh?.key(coverUrl, songRevision) ?: currentCover.assetRefreshKey,
    assetRefresh = currentCover.assetRefresh
)

internal fun nowPlayingBlurAssetVersion(cover: NowPlayingOverlayCover): String =
    "${cover.assetRefreshKey}:${cover.songKey}:${cover.url}"

internal fun nowPlayingBlurRequestKey(
    coverUrl: String?,
    songKey: String?,
    blurStrength: Float,
    assetVersion: String
): String? = coverUrl?.takeIf(String::isNotBlank)?.let { url ->
    "nowplaying-blur:$songKey:$url:$blurStrength:$assetVersion"
}

internal fun shouldShowStableNowPlayingBlur(
    stableCoverUrl: String?,
    requestedCoverUrl: String?,
    stableBlurStrength: Float?,
    requestedBlurStrength: Float
): Boolean = stableCoverUrl != null &&
    (stableCoverUrl != requestedCoverUrl || stableBlurStrength != requestedBlurStrength)

internal fun resolveNowPlayingBlurLoadFailure(
    latestRequestKey: String?,
    expectedRequestKey: String?,
    stableCoverUrl: String?,
    previousFailure: Boolean
): Boolean = if (latestRequestKey == expectedRequestKey) {
    stableCoverUrl.isNullOrBlank()
} else {
    previousFailure
}

internal fun shouldDisableNowPlayingBlurNetwork(
    offlineMode: Boolean,
    coverUrl: String?
): Boolean = offlineMode && isRemoteImageSource(coverUrl)

internal fun shouldUseNowPlayingBlur(hasCoverBlur: Boolean, loadFailed: Boolean): Boolean =
    hasCoverBlur && !loadFailed

internal fun selectNowPlayingAccentCoverUrl(
    useBlur: Boolean,
    stableCoverUrl: String?,
    requestedCoverUrl: String?
): String? = if (useBlur) stableCoverUrl ?: requestedCoverUrl else requestedCoverUrl
