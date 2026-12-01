package moe.ouom.neriplayer.core.player.lan.relay

import java.io.File
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.ltw.mapping.trustedListenTogetherStreamUrls
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

internal data class LanNeteaseFallbackCandidate(
    val url: String,
    val mimeType: String?,
    val audioInfo: PlaybackAudioInfo,
    val local: Boolean,
)

internal data class LanOpenedNeteaseFallback<T>(val value: T, val audioInfo: PlaybackAudioInfo)

internal suspend fun <T> openLanNeteaseFallback(
    channelId: String,
    local: suspend () -> SongUrlResult?,
    bili: suspend () -> SongUrlResult?,
    open: suspend (LanNeteaseFallbackCandidate) -> T,
    onFailure: (Exception) -> Unit = {},
): LanOpenedNeteaseFallback<T>? {
    if (channelId != "netease") return null
    val matchedLocal = resolveFallback(local, onFailure)
    if (matchedLocal != null) {
        openFallbackCandidates(localCandidates(matchedLocal), open, onFailure)?.let { return it }
    }
    val matchedBili = resolveFallback(bili, onFailure) ?: return null
    return openFallbackCandidates(biliCandidates(matchedBili), open, onFailure)
}

private suspend fun resolveFallback(
    resolve: suspend () -> SongUrlResult?, onFailure: (Exception) -> Unit,
): SongUrlResult.Success? = try { resolve() as? SongUrlResult.Success }
catch (cancelled: CancellationException) { throw cancelled }
catch (error: Exception) {
    currentCoroutineContext().ensureActive()
    onFailure(error)
    null
}

private suspend fun <T> openFallbackCandidates(
    candidates: List<LanNeteaseFallbackCandidate>, open: suspend (LanNeteaseFallbackCandidate) -> T,
    onFailure: (Exception) -> Unit,
): LanOpenedNeteaseFallback<T>? {
    for (candidate in candidates) {
        currentCoroutineContext().ensureActive()
        try { return LanOpenedNeteaseFallback(open(candidate), candidate.audioInfo) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            onFailure(error)
        }
    }
    return null
}

private fun localCandidates(result: SongUrlResult.Success): List<LanNeteaseFallbackCandidate> {
    val info = result.audioInfo ?: return emptyList()
    if (result.isPreviewClip || info.source != PlaybackAudioSource.LOCAL ||
        (!result.isNeteaseLocalFallback && !info.isNeteaseLocalFallback)) return emptyList()
    return result.playbackUrls().filter(::isHostLocalReference).map { url ->
        LanNeteaseFallbackCandidate(url, result.mimeType ?: info.mimeType, info, local = true)
    }
}

private fun isHostLocalReference(url: String): Boolean {
    if (File(url).isAbsolute) return true
    val scheme = runCatching { URI(url).scheme?.lowercase(Locale.ROOT) }.getOrNull()
    return scheme == "content" || scheme == "file"
}

private fun biliCandidates(result: SongUrlResult.Success): List<LanNeteaseFallbackCandidate> {
    val primary = PlaybackUrlCandidate(result.url, result.candidateUrls, result.mimeType,
        audioInfo = result.audioInfo, isPreviewClip = result.isPreviewClip)
    val attempted = mutableSetOf<String>()
    return (listOf(primary) + result.fallbackCandidates).flatMap { candidate ->
        val info = candidate.audioInfo ?: result.audioInfo
        if (candidate.isPreviewClip || info?.source != PlaybackAudioSource.BILIBILI) emptyList()
        else trustedListenTogetherStreamUrls("bilibili", candidate.playbackUrls())
            .filter(attempted::add).map { url ->
                LanNeteaseFallbackCandidate(url, candidate.mimeType ?: info.mimeType, info, local = false)
            }
    }
}
