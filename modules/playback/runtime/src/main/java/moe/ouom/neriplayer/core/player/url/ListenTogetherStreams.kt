package moe.ouom.neriplayer.core.player.url

import androidx.media3.common.PlaybackException
import java.security.MessageDigest
import kotlin.math.abs
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.engine.datasource.reusablePlaybackResourceCacheKey
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.ltw.sameTrackAs
import moe.ouom.neriplayer.core.player.ltw.toSongItem
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.quality.TrafficAwarePlaybackQuality
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.ltw.mapping.MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES
import moe.ouom.neriplayer.data.ltw.mapping.trustedListenTogetherStreamUrls
import moe.ouom.neriplayer.data.ltw.playback.currentTrack
import moe.ouom.neriplayer.data.ltw.validation.format
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomStatuses
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackQualityOption
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.extension.isExternalCatalogSong
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.sync.mapping.toSongItem
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.playback.parser.NeteasePlaybackResponseParser
import moe.ouom.neriplayer.platform.youtube.api.playback.isTrustedYouTubeDirectUrlForStrictRecovery
import moe.ouom.neriplayer.core.player.url.refresh.resolveYouTubePlaybackRecoveryStrategy

internal const val LISTEN_TOGETHER_STREAM_CACHE_KEY_PREFIX = "listen-together-stream"

private const val LISTEN_TOGETHER_QUALITY_FRAGMENT_KEY = "neriplayer-ltw-quality="

internal fun listenTogetherYouTubeRecoveryStrategy(
    preferredQualityKey: String,
    progressiveRelay: Boolean,
    recovery: YouTubePlaybackRecoveryStrategy? = null
): YouTubePlaybackRecoveryStrategy {
    val strategy = recovery ?: YouTubePlaybackRecoveryStrategy(
        preferredQualityOverride = preferredQualityKey,
        requireDirect = progressiveRelay,
        preferM4a = false
    )
    return if (progressiveRelay) strategy.copy(requireDirect = true, allowUnverifiedDirectFallback = false) else strategy
}

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal fun listenTogetherYouTubeRecoveryForHttpStatus(channelId: String, httpStatus: Int): YouTubePlaybackRecoveryStrategy? {
    if (channelId != ListenTogetherChannels.YOUTUBE_MUSIC || httpStatus != 403) return null
    return resolveYouTubePlaybackRecoveryStrategy(
        PlaybackException("LAN source rejected", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS),
        isOfflineCache = false
    )
}

internal fun lanPlayableStreamUrls(channelId: String, streamUrls: List<String>): List<String> {
    val candidates = if (channelId == ListenTogetherChannels.YOUTUBE_MUSIC) {
        streamUrls.filter { isTrustedYouTubeDirectUrlForStrictRecovery(stripListenTogetherStreamQualityMetadata(it)) }
    } else streamUrls
    return trustedListenTogetherStreamUrls(channelId, candidates)
}

internal fun shouldPublishCurrentListenTogetherStream(
    listenTogetherActive: Boolean,
    isCurrentUserController: Boolean
): Boolean {
    return !listenTogetherActive || isCurrentUserController
}

private fun isListenTogetherSessionStreamCandidate(candidate: PlaybackUrlCandidate): Boolean {
    return candidate.cacheKeyOverride?.startsWith(LISTEN_TOGETHER_STREAM_CACHE_KEY_PREFIX) == true
}

internal fun resolveListenTogetherPublishedStreamAudioInfo(
    matchingCandidate: PlaybackUrlCandidate?,
    currentCandidate: PlaybackUrlCandidate?,
    currentAudioInfo: PlaybackAudioInfo?
): PlaybackAudioInfo? {
    return matchingCandidate?.audioInfo
        ?: currentAudioInfo.takeIf {
            matchingCandidate != null && matchingCandidate === currentCandidate
        }
}

internal fun listenTogetherPlaybackSource(song: SongItem): PlaybackAudioSource {
    return when {
        song.isServerSong() -> PlaybackAudioSource.SUBSONIC
        song.isModSong() -> PlaybackAudioSource.MOD
        song.channelId == ListenTogetherChannels.YOUTUBE_MUSIC || PlaybackMediaItemFactory.isYouTubeSource(song) ->
            PlaybackAudioSource.YOUTUBE_MUSIC
        song.channelId == ListenTogetherChannels.BILIBILI || PlaybackMediaItemFactory.isBiliSource(song) ->
            PlaybackAudioSource.BILIBILI
        else -> PlaybackAudioSource.NETEASE
    }
}

internal fun decorateListenTogetherStreamUrl(
    streamUrl: String,
    source: PlaybackAudioSource,
    qualityKey: String?
): String {
    val normalizedQualityKey = normalizeListenTogetherQualityKey(source, qualityKey)
        ?: return streamUrl
    val marker = "$LISTEN_TOGETHER_QUALITY_FRAGMENT_KEY${listenTogetherSourceKey(source)}:"
    val baseUrl = streamUrl.substringBefore('#')
    val existingFragments = streamUrl
        .substringAfter('#', missingDelimiterValue = "")
        .split('&')
        .filter { it.isNotBlank() && !it.startsWith(LISTEN_TOGETHER_QUALITY_FRAGMENT_KEY) }
    val fragments = existingFragments + "$marker$normalizedQualityKey"
    return if (fragments.isEmpty()) baseUrl else "$baseUrl#${fragments.joinToString("&")}"
}

internal fun listenTogetherQualityKeyFromStreamUrl(
    streamUrl: String,
    source: PlaybackAudioSource
): String? {
    val sourceKey = listenTogetherSourceKey(source)
    val prefix = "$LISTEN_TOGETHER_QUALITY_FRAGMENT_KEY$sourceKey:"
    return streamUrl
        .substringAfter('#', missingDelimiterValue = "")
        .split('&')
        .firstOrNull { it.startsWith(prefix) }
        ?.removePrefix(prefix)
        ?.let { normalizeListenTogetherQualityKey(source, it) }
}

internal fun stripListenTogetherStreamQualityMetadata(streamUrl: String): String {
    val fragment = streamUrl.substringAfter('#', missingDelimiterValue = "")
    if (!fragment.contains(LISTEN_TOGETHER_QUALITY_FRAGMENT_KEY)) return streamUrl
    val remainingFragments = fragment
        .split('&')
        .filter { it.isNotBlank() && !it.startsWith(LISTEN_TOGETHER_QUALITY_FRAGMENT_KEY) }
    val baseUrl = streamUrl.substringBefore('#')
    return if (remainingFragments.isEmpty()) {
        baseUrl
    } else {
        "$baseUrl#${remainingFragments.joinToString("&")}"
    }
}

internal fun orderListenTogetherStreamUrlsForPreference(
    streamUrls: List<String>,
    source: PlaybackAudioSource,
    preferredQualityKey: String
): List<String> {
    val preferredRank = listenTogetherQualityRank(source, preferredQualityKey)
    val fallbackRank = preferredRank ?: 0
    return streamUrls
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinctBy { it.substringBefore('#') }
        .withIndex()
        .sortedWith(
            compareBy<IndexedValue<String>> {
                val rank = listenTogetherQualityKeyFromStreamUrl(it.value, source)
                    ?.let { key -> listenTogetherQualityRank(source, key) }
                rank?.let { qualityRank -> abs(qualityRank - fallbackRank) } ?: Int.MAX_VALUE
            }.thenBy {
                val rank = listenTogetherQualityKeyFromStreamUrl(it.value, source)
                    ?.let { key -> listenTogetherQualityRank(source, key) }
                when {
                    rank == null -> 2
                    rank <= fallbackRank -> 0
                    else -> 1
                }
            }.thenByDescending {
                listenTogetherQualityKeyFromStreamUrl(it.value, source)
                    ?.let { key -> listenTogetherQualityRank(source, key) }
                    ?: Int.MIN_VALUE
            }.thenBy { it.index }
        )
        .map { it.value }
}

internal fun listenTogetherQualityRank(
    source: PlaybackAudioSource,
    qualityKey: String?
): Int? {
    val normalized = normalizeListenTogetherQualityKey(source, qualityKey) ?: return null
    return when (source) {
        PlaybackAudioSource.NETEASE -> NETEASE_LISTEN_TOGETHER_QUALITY_ORDER
        PlaybackAudioSource.BILIBILI -> BILI_LISTEN_TOGETHER_QUALITY_ORDER
        PlaybackAudioSource.YOUTUBE_MUSIC -> YOUTUBE_LISTEN_TOGETHER_QUALITY_ORDER
        PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC, PlaybackAudioSource.MOD -> emptyList()
    }.indexOf(normalized).takeIf { it >= 0 }
}

/** 模组报的音质名和网易云是同一套；一起听不比较模组的音源，所以不放进 [listenTogetherQualityRank] */
internal fun playbackQualityRank(source: PlaybackAudioSource, qualityKey: String?): Int? =
    listenTogetherQualityRank(if (source == PlaybackAudioSource.MOD) PlaybackAudioSource.NETEASE else source, qualityKey)

internal fun listenTogetherQualityMatchesPreference(
    source: PlaybackAudioSource,
    actualQualityKey: String?,
    preferredQualityKey: String?
): Boolean {
    val actual = normalizeListenTogetherQualityKey(source, actualQualityKey) ?: return false
    val preferred = normalizeListenTogetherQualityKey(source, preferredQualityKey) ?: return false
    return actual == preferred
}

private fun normalizeListenTogetherQualityKey(
    source: PlaybackAudioSource,
    qualityKey: String?
): String? {
    val normalized = qualityKey?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
    return when (source) {
        PlaybackAudioSource.NETEASE -> normalized.takeIf {
            it in NETEASE_LISTEN_TOGETHER_QUALITY_ORDER
        }
        PlaybackAudioSource.BILIBILI -> normalized.takeIf {
            it in BILI_LISTEN_TOGETHER_QUALITY_ORDER
        }
        PlaybackAudioSource.YOUTUBE_MUSIC -> normalized.takeIf {
            it in YOUTUBE_LISTEN_TOGETHER_QUALITY_ORDER
        }
        PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC, PlaybackAudioSource.MOD -> null
    }
}

private fun listenTogetherSourceKey(source: PlaybackAudioSource): String {
    return when (source) {
        PlaybackAudioSource.NETEASE -> "netease"
        PlaybackAudioSource.BILIBILI -> "bili"
        PlaybackAudioSource.YOUTUBE_MUSIC -> "youtube"
        PlaybackAudioSource.SUBSONIC -> "subsonic"
        PlaybackAudioSource.MOD -> "mod"
        PlaybackAudioSource.LOCAL -> "local"
    }
}

private val NETEASE_LISTEN_TOGETHER_QUALITY_ORDER = listOf(
    "standard",
    "higher",
    "exhigh",
    "lossless",
    "hires",
    "jyeffect",
    "sky",
    "jymaster"
)

private val BILI_LISTEN_TOGETHER_QUALITY_ORDER = listOf(
    "low",
    "medium",
    "high",
    "lossless",
    "hires",
    "dolby"
)

private val YOUTUBE_LISTEN_TOGETHER_QUALITY_ORDER = listOf(
    "low",
    "medium",
    "high",
    "very_high"
)

internal fun isShareableListenTogetherStreamResolution(result: SongUrlResult): Boolean {
    return shareableListenTogetherStreamUrls(result).isNotEmpty()
}

internal fun shareableListenTogetherStreamUrls(result: SongUrlResult): List<String> {
    val success = result as? SongUrlResult.Success ?: return emptyList()
    return success.playbackCandidates()
        .asSequence()
        .filterNot { candidate -> candidate.isPreviewClip }
        .flatMap { candidate -> candidate.playbackUrls().asSequence() }
        .filter(::isDirectHttpStreamUrl)
        .distinct()
        .take(MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES)
        .toList()
}

internal fun collectListenTogetherShareableStreamUrls(
    currentMediaUrl: String?,
    currentPlaybackCandidate: PlaybackUrlCandidate?,
    activePlaybackCandidates: List<PlaybackUrlCandidate>,
    allowUntrackedCurrentStream: Boolean
): List<String> {
    val normalizedCurrentMediaUrl = currentMediaUrl?.trim().orEmpty()
    return buildList {
        when {
            currentPlaybackCandidate == null &&
                allowUntrackedCurrentStream &&
                isDirectHttpStreamUrl(normalizedCurrentMediaUrl) -> {
                add(normalizedCurrentMediaUrl)
            }

            currentPlaybackCandidate?.isPreviewClip == false &&
                currentPlaybackCandidate.playbackUrls().any {
                    it == normalizedCurrentMediaUrl
                } -> {
                add(normalizedCurrentMediaUrl)
            }
        }
        activePlaybackCandidates
            .asSequence()
            .filterNot { candidate -> candidate.isPreviewClip }
            .flatMap { candidate -> candidate.playbackUrls().asSequence() }
            .filter(::isDirectHttpStreamUrl)
            .forEach(::add)
    }.map { it.trim() }
        .distinct()
        .take(MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES)
}

private fun isDirectHttpStreamUrl(value: String): Boolean {
    return value.startsWith("https://", ignoreCase = true) ||
        value.startsWith("http://", ignoreCase = true)
}

internal fun buildListenTogetherFallbackAudioInfo(
    source: PlaybackAudioSource,
    preferredQualityKey: String,
    getLocalizedString: (Int) -> String
): PlaybackAudioInfo {
    return when (source) {
        PlaybackAudioSource.NETEASE -> buildNeteaseOfflineCacheAudioInfo(
            preferredQualityKey = preferredQualityKey,
            getLocalizedString = getLocalizedString
        )
        PlaybackAudioSource.YOUTUBE_MUSIC -> buildYouTubeOfflineCacheAudioInfo(
            preferredQualityKey = preferredQualityKey,
            getLocalizedString = getLocalizedString
        )
        PlaybackAudioSource.BILIBILI -> {
            val qualityKey = preferredQualityKey.trim().lowercase().ifBlank { "high" }
            PlaybackAudioInfo(
                source = PlaybackAudioSource.BILIBILI,
                qualityKey = qualityKey,
                qualityLabel = qualityLabelForBili(qualityKey, getLocalizedString),
                qualityOptions = LISTEN_TOGETHER_BILI_QUALITY_OPTIONS.map { key ->
                    PlaybackQualityOption(key, qualityLabelForBili(key, getLocalizedString))
                }
            )
        }
        PlaybackAudioSource.SUBSONIC, PlaybackAudioSource.MOD -> PlaybackAudioInfo(source = source)
        PlaybackAudioSource.LOCAL -> PlaybackAudioInfo(source = PlaybackAudioSource.LOCAL)
    }
}

private val LISTEN_TOGETHER_BILI_QUALITY_OPTIONS = listOf(
    "dolby",
    "hires",
    "lossless",
    "high",
    "medium",
    "low"
)

internal fun mergeListenTogetherFallbackResult(
    localResult: SongUrlResult,
    listenTogetherFallback: SongUrlResult.Success?,
    preferredQualityKey: String? = null
): SongUrlResult {
    listenTogetherFallback ?: return localResult
    val fallbackMatchesPreference = listenTogetherFallback.audioInfo?.let { audioInfo ->
        listenTogetherQualityKeyFromStreamUrl(
            streamUrl = listenTogetherFallback.url,
            source = audioInfo.source
        )?.let { actualQualityKey ->
            listenTogetherQualityMatchesPreference(
                source = audioInfo.source,
                actualQualityKey = actualQualityKey,
                preferredQualityKey = preferredQualityKey
            )
        }
    } == true
    return when (localResult) {
        is SongUrlResult.Success -> {
            if (localResult.isPreviewClip) {
                listenTogetherFallback.copy(
                    durationMs = listenTogetherFallback.durationMs ?: localResult.durationMs,
                    mimeType = listenTogetherFallback.mimeType ?: localResult.mimeType,
                    audioInfo = listenTogetherFallback.audioInfo ?: localResult.audioInfo,
                    fallbackCandidates = listenTogetherFallback.fallbackCandidates +
                        localResult.fallbackCandidates.filterNot { candidate ->
                            candidate.isPreviewClip
                        }
                )
            } else if (fallbackMatchesPreference) {
                listenTogetherFallback.copy(
                    durationMs = listenTogetherFallback.durationMs ?: localResult.durationMs,
                    mimeType = listenTogetherFallback.mimeType ?: localResult.mimeType,
                    fallbackCandidates = listenTogetherFallback.fallbackCandidates +
                        localResult.playbackCandidates()
                )
            } else {
                localResult.copy(
                    fallbackCandidates = localResult.fallbackCandidates +
                        listenTogetherFallback.playbackCandidates()
                )
            }
        }
        SongUrlResult.Failure,
        SongUrlResult.RequiresLogin -> listenTogetherFallback
        SongUrlResult.WaitingForAuthoritativeStream ->
            if (fallbackMatchesPreference) listenTogetherFallback else localResult
    }
}

internal fun shouldUseDirectStreamShortcut(
    forceRefresh: Boolean,
    hasListenTogetherFallback: Boolean
): Boolean {
    return !forceRefresh && !hasListenTogetherFallback
}

internal fun hasUsableListenTogetherLocalDirectStream(
    currentSongMatchesTarget: Boolean,
    currentSongHasDirectStream: Boolean,
    currentMediaHasDirectStream: Boolean,
    currentPlaybackCandidateIsPreview: Boolean
): Boolean {
    if (!currentSongMatchesTarget || currentPlaybackCandidateIsPreview) return false
    return currentSongHasDirectStream || currentMediaHasDirectStream
}

internal fun resolvePlaybackAudioInfoForListenTogetherStreamCandidate(
    candidate: PlaybackUrlCandidate?,
    resolvedAudioInfo: PlaybackAudioInfo?,
    existingAudioInfo: PlaybackAudioInfo?
): PlaybackAudioInfo? {
    val selectedAudioInfo = candidate?.audioInfo ?: resolvedAudioInfo
    if (
        candidate?.cacheKeyOverride?.startsWith(LISTEN_TOGETHER_STREAM_CACHE_KEY_PREFIX) != true
    ) {
        return selectedAudioInfo
    }
    return selectedAudioInfo ?: existingAudioInfo
}

internal fun listenTogetherStreamCacheKey(stableKey: String, streamUrl: String): String {
    val resourceIdentity = reusablePlaybackResourceCacheKey(streamUrl) ?: streamUrl
    return "$LISTEN_TOGETHER_STREAM_CACHE_KEY_PREFIX-${sha256Hex(stableKey)}" +
        "-${sha256Hex(resourceIdentity)}"
}

private fun sha256Hex(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }.take(24)
}

internal class ListenTogetherStreams(
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val trafficAwarePlaybackQuality: TrafficAwarePlaybackQuality,
    private val neteaseClient: () -> NeteaseClient,
    private val port: ListenTogetherStreamsPort
) {
    internal suspend fun resolveNeteaseListenTogetherPlaybackResponse(
        song: SongItem,
        requestedQuality: String
    ): NeteasePlaybackResponseParser.PlaybackResult? {
        val response = runCatching {
            neteaseClient().getSongDownloadUrl(song.id, level = requestedQuality)
        }.onFailure { failure ->
            NPLogger.fallback("LAN-Source", "stage=netease-resolve quality=$requestedQuality id=${song.id} failed", failure)
        }.getOrNull() ?: return null
        val parsed = NeteasePlaybackResponseParser.parsePlayback(response, song.durationMs)
        val outcome = when (parsed) {
            is NeteasePlaybackResponseParser.PlaybackResult.Success -> "SUCCESS_${parsed.notice}"
            is NeteasePlaybackResponseParser.PlaybackResult.Failure -> "FAILURE_${parsed.reason}"
            is NeteasePlaybackResponseParser.PlaybackResult.RequiresLogin -> "LOGIN"
        }
        NPLogger.i("LAN-Source", "stage=netease-resolve quality=$requestedQuality id=${song.id} outcome=$outcome")
        return parsed
    }

    internal fun currentListenTogetherShareableStreamUrls(): List<String> {
        val currentSong = nowPlaying.currentSong.value
        val currentSource = currentSong?.let(::listenTogetherPlaybackSource)
        if (
            !shouldPublishCurrentListenTogetherStream(
                listenTogetherActive = listenTogetherGate.isActive(),
                isCurrentUserController = listenTogetherGate.isCurrentUserController()
            )
        ) {
            return emptyList()
        }
        val currentCandidate = playbackAttempt.currentCandidate()
            ?.takeUnless(::isListenTogetherSessionStreamCandidate)
        val shareableCandidates = playbackAttempt.candidates
            .filterNot(::isListenTogetherSessionStreamCandidate)
        return collectListenTogetherShareableStreamUrls(
            currentMediaUrl = currentMedia.mediaUrl.value,
            currentPlaybackCandidate = currentCandidate,
            activePlaybackCandidates = shareableCandidates,
            allowUntrackedCurrentStream = currentSong != null &&
                (PlaybackMediaItemFactory.isYouTubeSource(currentSong) || PlaybackMediaItemFactory.isBiliSource(currentSong))
        ).map { streamUrl ->
            val matchingCandidate = sequenceOf(currentCandidate)
                .filterNotNull()
                .plus(shareableCandidates.asSequence())
                .firstOrNull { candidate ->
                    candidate.playbackUrls().any { candidateUrl ->
                        stripListenTogetherStreamQualityMetadata(candidateUrl) ==
                            stripListenTogetherStreamQualityMetadata(streamUrl)
                    }
                }
            val audioInfo = resolveListenTogetherPublishedStreamAudioInfo(
                matchingCandidate = matchingCandidate,
                currentCandidate = currentCandidate,
                currentAudioInfo = currentMedia.audioInfo.value
            )
            decorateListenTogetherStreamUrl(
                streamUrl = streamUrl,
                source = audioInfo?.source ?: currentSong?.let(::listenTogetherPlaybackSource)
                    ?: return@map streamUrl,
                qualityKey = audioInfo?.qualityKey
            )
        }.distinct()
            .take(
                currentSource?.let(::maxListenTogetherStreamUrlCandidates)
                    ?: MAX_LISTEN_TOGETHER_STREAM_URL_CANDIDATES
            )
    }

    internal fun listenTogetherFallbackStreamUrls(song: SongItem): List<String> {
        if (!listenTogetherGate.isActive() || listenTogetherGate.isCurrentUserController()) return emptyList()
        val room = listenTogetherGate.roomState() ?: return emptyList()
        if (!room.settings.shareAudioLinks || room.roomStatus != ListenTogetherRoomStatuses.ACTIVE) {
            return emptyList()
        }
        val targetTrack = room.currentTrack() ?: return emptyList()
        if (!song.sameTrackAs(targetTrack.toSongItem())) return emptyList()
        return trustedListenTogetherStreamUrls(
            channelId = targetTrack.channelId,
            streamUrls = targetTrack.streamUrls,
            legacyStreamUrl = targetTrack.streamUrl
        )
    }

    internal fun listenTogetherFallbackResult(song: SongItem): SongUrlResult.Success? {
        if (song.isExternalCatalogSong()) return null
        val source = listenTogetherPlaybackSource(song)
        val preferredQualityKey = when (source) {
            PlaybackAudioSource.NETEASE -> trafficAwarePlaybackQuality.effectiveNeteaseQuality()
            PlaybackAudioSource.BILIBILI -> trafficAwarePlaybackQuality.effectiveBiliQuality()
            PlaybackAudioSource.YOUTUBE_MUSIC -> trafficAwarePlaybackQuality.effectiveYouTubeQuality()
            PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC, PlaybackAudioSource.MOD -> ""
        }
        val legacyAudioInfo = listenTogetherFallbackAudioInfo(song)
        val candidates = orderListenTogetherStreamUrlsForPreference(
            streamUrls = listenTogetherFallbackStreamUrls(song),
            source = source,
            preferredQualityKey = preferredQualityKey
        ).map { streamUrl ->
            val actualQualityKey = listenTogetherQualityKeyFromStreamUrl(streamUrl, source)
                ?: legacyAudioInfo.qualityKey
                ?: preferredQualityKey
            PlaybackUrlCandidate(
                url = streamUrl,
                audioInfo = buildListenTogetherFallbackAudioInfo(
                    source = source,
                    preferredQualityKey = actualQualityKey,
                    getLocalizedString = { port.getLocalizedString(it) }
                ),
                cacheKeyOverride = listenTogetherStreamCacheKey(song.stableKey(), streamUrl)
            )
        }
        val primary = candidates.firstOrNull() ?: return null
        return SongUrlResult.Success(
            url = primary.url,
            audioInfo = primary.audioInfo,
            cacheKeyOverride = primary.cacheKeyOverride,
            fallbackCandidates = candidates.drop(1)
        )
    }

    internal fun listenTogetherPreferredQualityKey(song: SongItem): String? {
        return when (listenTogetherPlaybackSource(song)) {
            PlaybackAudioSource.NETEASE -> trafficAwarePlaybackQuality.effectiveNeteaseQuality()
            PlaybackAudioSource.BILIBILI -> trafficAwarePlaybackQuality.effectiveBiliQuality()
            PlaybackAudioSource.YOUTUBE_MUSIC -> trafficAwarePlaybackQuality.effectiveYouTubeQuality()
            PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC, PlaybackAudioSource.MOD -> null
        }
    }

    private fun listenTogetherFallbackAudioInfo(song: SongItem): PlaybackAudioInfo {
        val currentAudioInfo = currentMedia.audioInfo.value
            ?.takeIf { nowPlaying.currentSong.value?.sameTrackAs(song) == true }
            ?.takeIf { !it.qualityLabel.isNullOrBlank() }
        if (currentAudioInfo != null) return currentAudioInfo

        return when {
            PlaybackMediaItemFactory.isYouTubeSource(song) -> buildListenTogetherFallbackAudioInfo(
                source = PlaybackAudioSource.YOUTUBE_MUSIC,
                preferredQualityKey = trafficAwarePlaybackQuality.effectiveYouTubeQuality(),
                getLocalizedString = { port.getLocalizedString(it) }
            )
            PlaybackMediaItemFactory.isBiliSource(song) -> buildListenTogetherFallbackAudioInfo(
                source = PlaybackAudioSource.BILIBILI,
                preferredQualityKey = trafficAwarePlaybackQuality.effectiveBiliQuality(),
                getLocalizedString = { port.getLocalizedString(it) }
            )
            else -> buildListenTogetherFallbackAudioInfo(
                source = PlaybackAudioSource.NETEASE,
                preferredQualityKey = trafficAwarePlaybackQuality.effectiveNeteaseQuality(),
                getLocalizedString = { port.getLocalizedString(it) }
            )
        }
    }

    internal fun isCurrentListenTogetherFallbackMediaUrl(): Boolean {
        val currentUrl = currentMedia.mediaUrl.value ?: return false
        val candidate = playbackAttempt.currentCandidate() ?: return false
        return candidate.url == currentUrl &&
            candidate.cacheKeyOverride?.startsWith(LISTEN_TOGETHER_STREAM_CACHE_KEY_PREFIX) == true
    }

    internal fun currentPlaybackRequiresListenTogetherAuthoritativeStream(): Boolean {
        if (currentMedia.mediaUrl.value.isNullOrBlank()) return true
        return playbackAttempt.currentCandidate()?.isPreviewClip == true
    }
}

internal interface ListenTogetherStreamsPort {
    fun getLocalizedString(resId: Int, vararg formatArgs: Any): String
}
