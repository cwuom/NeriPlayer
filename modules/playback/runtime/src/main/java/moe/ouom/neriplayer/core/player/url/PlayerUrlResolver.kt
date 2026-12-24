package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.data.model.extension.ModQualityKey
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackQualityOption
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.deriveCodecLabel
import moe.ouom.neriplayer.data.model.playback.estimateBitrateKbps
import moe.ouom.neriplayer.core.player.policy.audio.inferYouTubeQualityKeyFromBitrate
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliAudioStreamInfo
import moe.ouom.neriplayer.platform.netease.api.playback.parser.NeteasePlaybackResponseParser
import java.net.URLDecoder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal val NETEASE_QUALITY_FALLBACK_ORDER = listOf(
    "jymaster",
    "sky",
    "jyeffect",
    "hires",
    "lossless",
    "exhigh",
    "higher",
    "standard"
)

internal fun sanitizeNeteasePlaybackLogSummary(
    songId: Long,
    requestedLevel: String,
    parsed: NeteasePlaybackResponseParser.PlaybackResult
): String = when (parsed) {
    is NeteasePlaybackResponseParser.PlaybackResult.Success ->
        "id=$songId, level=$requestedLevel, resolvedLevel=${parsed.level}, type=${parsed.type}, " +
            "bitrateKbps=${parsed.bitrateKbps}, notice=${parsed.notice}, url=${playbackLogReference(parsed.url)}"
    NeteasePlaybackResponseParser.PlaybackResult.RequiresLogin ->
        "id=$songId, level=$requestedLevel, result=RequiresLogin"
    is NeteasePlaybackResponseParser.PlaybackResult.Failure ->
        "id=$songId, level=$requestedLevel, result=Failure(${parsed.reason})"
}

internal fun qualityLabelForNetease(key: String, getLocalizedString: (Int) -> String): String = when (key) {
    "standard" -> getLocalizedString(CoreCommonR.string.quality_standard)
    "higher" -> getLocalizedString(CoreCommonR.string.settings_audio_quality_higher)
    "exhigh" -> getLocalizedString(CoreCommonR.string.quality_very_high)
    "lossless" -> getLocalizedString(CoreCommonR.string.quality_lossless)
    "hires" -> getLocalizedString(CoreCommonR.string.quality_hires)
    "jyeffect" -> getLocalizedString(CoreCommonR.string.quality_hd_surround)
    "sky" -> getLocalizedString(CoreCommonR.string.quality_surround)
    "jymaster" -> getLocalizedString(CoreCommonR.string.settings_audio_quality_jymaster)
    else -> ModQualityKey.idOf(key) ?: key
}

internal fun qualityLabelForBili(key: String, getLocalizedString: (Int) -> String): String = when (key) {
    "dolby" -> getLocalizedString(CoreCommonR.string.quality_dolby)
    "hires" -> getLocalizedString(CoreCommonR.string.quality_hires)
    "lossless" -> getLocalizedString(CoreCommonR.string.quality_lossless)
    "high" -> getLocalizedString(CoreCommonR.string.settings_audio_quality_high)
    "medium" -> getLocalizedString(CoreCommonR.string.settings_audio_quality_medium)
    "low" -> getLocalizedString(CoreCommonR.string.settings_audio_quality_low)
    else -> key
}

internal fun qualityLabelForYouTube(key: String, getLocalizedString: (Int) -> String): String = when (key) {
    "low" -> getLocalizedString(CoreCommonR.string.settings_audio_quality_low)
    "medium" -> getLocalizedString(CoreCommonR.string.settings_audio_quality_medium)
    "high" -> getLocalizedString(CoreCommonR.string.settings_audio_quality_high)
    "very_high" -> getLocalizedString(CoreCommonR.string.quality_very_high)
    else -> key
}

internal fun buildNeteaseQualityOptions(getLocalizedString: (Int) -> String): List<PlaybackQualityOption> = listOf(
    PlaybackQualityOption("standard", qualityLabelForNetease("standard", getLocalizedString)),
    PlaybackQualityOption("higher", qualityLabelForNetease("higher", getLocalizedString)),
    PlaybackQualityOption("exhigh", qualityLabelForNetease("exhigh", getLocalizedString)),
    PlaybackQualityOption("lossless", qualityLabelForNetease("lossless", getLocalizedString)),
    PlaybackQualityOption("hires", qualityLabelForNetease("hires", getLocalizedString)),
    PlaybackQualityOption("jyeffect", qualityLabelForNetease("jyeffect", getLocalizedString)),
    PlaybackQualityOption("sky", qualityLabelForNetease("sky", getLocalizedString)),
    PlaybackQualityOption("jymaster", qualityLabelForNetease("jymaster", getLocalizedString))
)

internal fun buildYouTubeQualityOptions(getLocalizedString: (Int) -> String): List<PlaybackQualityOption> = listOf(
    PlaybackQualityOption("low", qualityLabelForYouTube("low", getLocalizedString)),
    PlaybackQualityOption("medium", qualityLabelForYouTube("medium", getLocalizedString)),
    PlaybackQualityOption("high", qualityLabelForYouTube("high", getLocalizedString)),
    PlaybackQualityOption("very_high", qualityLabelForYouTube("very_high", getLocalizedString))
)

internal fun inferBiliQualityKey(biliAudioStream: BiliAudioStreamInfo): String {
    val qualityTag = biliAudioStream.qualityTag?.trim()?.lowercase()
    val mimeType = biliAudioStream.mimeType
        .substringBefore(';')
        .trim()
        .lowercase()
    return when {
        qualityTag == "dolby" -> "dolby"
        qualityTag == "hires" -> "hires"
        qualityTag == "lossless" -> "lossless"
        mimeType == "audio/flac" || mimeType == "audio/x-flac" -> "lossless"
        biliAudioStream.bitrateKbps >= 180 -> "high"
        biliAudioStream.bitrateKbps >= 120 -> "medium"
        else -> "low"
    }
}

internal fun buildBiliQualityOptions(
    availableStreams: List<BiliAudioStreamInfo>,
    getLocalizedString: (Int) -> String
): List<PlaybackQualityOption> {
    val availableKeys = availableStreams
        .map(::inferBiliQualityKey)
        .distinct()
    val orderedKeys = listOf("dolby", "hires", "lossless", "high", "medium", "low")
    return orderedKeys
        .filter { it in availableKeys }
        .map { PlaybackQualityOption(it, qualityLabelForBili(it, getLocalizedString)) }
}

internal fun normalizeNeteaseMimeType(type: String?): String? {
    val normalizedType = type
        ?.trim()
        ?.lowercase()
        ?.takeIf { it.isNotBlank() }
        ?: return null
    return when (normalizedType) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "m4a", "mp4" -> "audio/mp4"
        else -> if (normalizedType.contains('/')) normalizedType else "audio/$normalizedType"
    }
}

internal fun buildNeteasePlaybackAudioInfo(
    parsed: NeteasePlaybackResponseParser.PlaybackResult.Success,
    resolvedQualityKey: String,
    fallbackDurationMs: Long,
    getLocalizedString: (Int) -> String
): PlaybackAudioInfo {
    val mimeType = normalizeNeteaseMimeType(parsed.type)
    val actualQualityKey = resolveNeteasePlaybackQualityKey(
        parsed = parsed,
        requestedQualityKey = resolvedQualityKey
    )
    return PlaybackAudioInfo(
        source = PlaybackAudioSource.NETEASE,
        qualityKey = actualQualityKey,
        qualityLabel = qualityLabelForNetease(actualQualityKey, getLocalizedString),
        qualityOptions = buildNeteaseQualityOptions(getLocalizedString),
        codecLabel = deriveCodecLabel(mimeType) ?: parsed.type?.uppercase(),
        mimeType = mimeType,
        bitrateKbps = if (parsed.notice == NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP) {
            null
        } else {
            parsed.bitrateKbps ?: estimateBitrateKbps(parsed.contentLength, fallbackDurationMs)
        },
        limit = parsed.notice?.let { PlaybackLimit(PlaybackLimit.Kind.Preview) }
    )
}

internal fun resolveNeteasePlaybackQualityKey(
    parsed: NeteasePlaybackResponseParser.PlaybackResult.Success,
    requestedQualityKey: String
): String {
    normalizeNeteaseQualityKey(parsed.level)?.let { return it }

    val normalizedType = parsed.type?.trim()?.lowercase().orEmpty()
    val bitrateKbps = parsed.bitrateKbps
    return when {
        normalizedType == "flac" || normalizedType == "audio/flac" -> "lossless"
        bitrateKbps != null && bitrateKbps >= 900 -> "lossless"
        bitrateKbps != null && bitrateKbps >= 300 -> "exhigh"
        bitrateKbps != null && bitrateKbps >= 180 -> "higher"
        bitrateKbps != null && bitrateKbps > 0 -> "standard"
        normalizedType == "mp3" || normalizedType == "audio/mpeg" -> "standard"
        else -> normalizeNeteaseQualityKey(requestedQualityKey) ?: "standard"
    }
}

internal fun normalizeNeteaseQualityKey(value: String?): String? {
    return value
        ?.trim()
        ?.lowercase()
        ?.takeIf { it in NETEASE_QUALITY_KEYS }
}

private val NETEASE_QUALITY_KEYS = setOf(
    "standard",
    "higher",
    "exhigh",
    "lossless",
    "hires",
    "jyeffect",
    "sky",
    "jymaster"
)

internal fun buildBiliPlaybackAudioInfo(
    selectedStream: BiliAudioStreamInfo,
    availableStreams: List<BiliAudioStreamInfo>,
    getLocalizedString: (Int) -> String
): PlaybackAudioInfo {
    val qualityKey = inferBiliQualityKey(selectedStream)
    return PlaybackAudioInfo(
        source = PlaybackAudioSource.BILIBILI,
        qualityKey = qualityKey,
        qualityLabel = qualityLabelForBili(qualityKey, getLocalizedString),
        qualityOptions = buildBiliQualityOptions(availableStreams, getLocalizedString),
        codecLabel = deriveCodecLabel(selectedStream.mimeType),
        mimeType = selectedStream.mimeType,
        bitrateKbps = selectedStream.bitrateKbps
    )
}

internal fun buildYouTubePlaybackAudioInfo(
    playableAudio: moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio,
    getLocalizedString: (Int) -> String
): PlaybackAudioInfo {
    val qualityKey = inferYouTubeQualityKeyFromBitrate(playableAudio.bitrateKbps)
    return PlaybackAudioInfo(
        source = PlaybackAudioSource.YOUTUBE_MUSIC,
        qualityKey = qualityKey,
        qualityLabel = qualityLabelForYouTube(qualityKey, getLocalizedString),
        qualityOptions = buildYouTubeQualityOptions(getLocalizedString),
        codecLabel = deriveCodecLabel(playableAudio.mimeType),
        mimeType = playableAudio.mimeType,
        bitrateKbps = playableAudio.bitrateKbps,
        sampleRateHz = playableAudio.sampleRateHz
    )
}

internal fun buildBiliRepresentationIdentity(stream: BiliAudioStreamInfo): String {
    return listOf(
        stream.id?.toString().orEmpty(),
        stream.qualityTag.orEmpty().trim().lowercase(),
        stream.mimeType.trim().lowercase(),
        stream.bitrateKbps.toString()
    ).joinToString(separator = "|")
}

internal fun buildYouTubeRepresentationIdentity(playableAudio: YouTubePlayableAudio): String {
    return listOf(
        extractYouTubeRepresentationItag(playableAudio.url).orEmpty(),
        playableAudio.mimeType.orEmpty().trim().lowercase(),
        playableAudio.bitrateKbps?.toString().orEmpty(),
        playableAudio.sampleRateHz?.toString().orEmpty(),
        playableAudio.streamType.name
    ).joinToString(separator = "|")
}

private fun extractYouTubeRepresentationItag(url: String): String? {
    val decodedUrl = runCatching {
        URLDecoder.decode(url, Charsets.UTF_8.name())
    }.getOrElse { url }
    return youtubeItagQueryPattern.findAll(decodedUrl)
        .lastOrNull()
        ?.groupValues
        ?.getOrNull(1)
        ?: youtubeItagPathPattern.find(decodedUrl)
            ?.groupValues
            ?.getOrNull(1)
}

private val youtubeItagQueryPattern = Regex("""(?:^|[;/?&])itag=(\d+)""")
private val youtubeItagPathPattern = Regex("""/itag/(\d+)""")

internal fun buildYouTubeOfflineCacheAudioInfo(
    preferredQualityKey: String,
    getLocalizedString: (Int) -> String
): PlaybackAudioInfo {
    val qualityKey = preferredQualityKey
        .trim()
        .lowercase()
        .ifBlank { "high" }
    return PlaybackAudioInfo(
        source = PlaybackAudioSource.YOUTUBE_MUSIC,
        qualityKey = qualityKey,
        qualityLabel = qualityLabelForYouTube(qualityKey, getLocalizedString),
        qualityOptions = buildYouTubeQualityOptions(getLocalizedString)
    )
}

internal fun buildNeteaseOfflineCacheAudioInfo(
    preferredQualityKey: String,
    getLocalizedString: (Int) -> String
): PlaybackAudioInfo {
    val qualityKey = preferredQualityKey
        .trim()
        .lowercase()
        .ifBlank { "exhigh" }
    return PlaybackAudioInfo(
        source = PlaybackAudioSource.NETEASE,
        qualityKey = qualityKey,
        qualityLabel = qualityLabelForNetease(qualityKey, getLocalizedString),
        qualityOptions = buildNeteaseQualityOptions(getLocalizedString)
    )
}

internal fun buildNeteaseQualityCandidates(preferredQuality: String): List<String> {
    val normalizedQuality = preferredQuality.trim().lowercase().ifBlank { "exhigh" }
    val preferredIndex = NETEASE_QUALITY_FALLBACK_ORDER.indexOf(normalizedQuality)
    return if (preferredIndex >= 0) {
        NETEASE_QUALITY_FALLBACK_ORDER.drop(preferredIndex)
    } else {
        listOf(normalizedQuality, "exhigh", "standard").distinct()
    }
}

internal fun shouldRetryNeteaseWithLowerQuality(
    reason: NeteasePlaybackResponseParser.FailureReason
): Boolean {
    return reason == NeteasePlaybackResponseParser.FailureReason.NO_PERMISSION ||
        reason == NeteasePlaybackResponseParser.FailureReason.NO_PLAY_URL
}

/**
 * 音质级联和换源都走完后，按服务端最后一次应答给失败分类：无版权（data.code=404、付费、不可试听）重试也拿不到；
 * 应答了却没给地址可能是风控；其余（非 200 应答、解析不了）按瞬时失败处理
 */
internal fun neteaseFailureKind(
    reason: NeteasePlaybackResponseParser.FailureReason?
): SongUrlFailureKind = when (reason) {
    NeteasePlaybackResponseParser.FailureReason.NO_PERMISSION -> SongUrlFailureKind.DEFINITIVE
    NeteasePlaybackResponseParser.FailureReason.NO_PLAY_URL -> SongUrlFailureKind.UNCONFIRMED
    NeteasePlaybackResponseParser.FailureReason.UNKNOWN,
    null -> SongUrlFailureKind.TRANSIENT
}

internal fun shouldRetryNeteaseWithLowerQualityAfterLogin(
    qualityIndex: Int,
    lastQualityIndex: Int
): Boolean {
    return qualityIndex in 0 until lastQualityIndex
}

/** 接口给的地址常是 http，同一个地址换成 https 也能取 */
internal fun neteaseStreamUrl(url: String): String =
    if (url.startsWith("http://")) url.replaceFirst("http://", "https://") else url

internal fun buildNeteaseSuccessResult(
    parsed: NeteasePlaybackResponseParser.PlaybackResult.Success,
    resolvedQualityKey: String,
    fallbackDurationMs: Long,
    getLocalizedString: (Int) -> String
): SongUrlResult.Success {
    val noticeMessage = when (parsed.notice) {
        NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP ->
            getLocalizedString(CoreCommonR.string.player_netease_preview_only)
        null -> null
    }
    return SongUrlResult.Success(
        url = neteaseStreamUrl(parsed.url),
        mimeType = normalizeNeteaseMimeType(parsed.type),
        noticeMessage = noticeMessage,
        expectedContentLength = parsed.contentLength,
        audioInfo = buildNeteasePlaybackAudioInfo(
            parsed = parsed,
            resolvedQualityKey = resolvedQualityKey,
            fallbackDurationMs = fallbackDurationMs,
            getLocalizedString = getLocalizedString
        ).copy(limit = noticeMessage?.let { PlaybackLimit(PlaybackLimit.Kind.Preview, message = it) }),
        isPreviewClip = parsed.notice == NeteasePlaybackResponseParser.Notice.PREVIEW_CLIP
    )
}

/**
 * 缓存与本次解析到的流容量不符即视为不同表示，需要整体失效
 *
 * 同一 videoId 不同解析轮次可能返回不同表示且共用缓存键，只判缓存偏小的方向时
 * 反向差值为负会直接放行，旧分片与新字节混写进同一个键后 seek 会读到跨流数据
 */
internal fun shouldReplaceCachedPreviewResource(
    cachedContentLength: Long,
    expectedContentLength: Long
): Boolean {
    if (cachedContentLength <= 0L || expectedContentLength <= 0L) {
        return false
    }
    val contentLengthGap = abs(expectedContentLength - cachedContentLength)
    if (contentLengthGap < 512L * 1024L) {
        return false
    }
    val smaller = min(cachedContentLength, expectedContentLength)
    val larger = max(cachedContentLength, expectedContentLength)
    return smaller * 100L < larger * 85L
}
