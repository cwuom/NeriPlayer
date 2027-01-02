package moe.ouom.neriplayer.data.settings.download

import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection

import moe.ouom.neriplayer.data.settings.SettingsKeys
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.bootstrap.readBootstrapSettingsSnapshotSync
import moe.ouom.neriplayer.data.settings.bootstrap.updateBootstrapDownloadFollowPlaybackAudioQuality
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.settings.setAutoSetting
import moe.ouom.neriplayer.data.settings.valueOf
import android.content.Context
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.logFailure

internal const val DEFAULT_DOWNLOAD_NETEASE_AUDIO_QUALITY = "exhigh"
internal const val DEFAULT_DOWNLOAD_YOUTUBE_AUDIO_QUALITY = "high"
internal const val DEFAULT_DOWNLOAD_BILI_AUDIO_QUALITY = "high"

private val DOWNLOAD_NETEASE_AUDIO_QUALITIES = setOf(
    "standard",
    "higher",
    "exhigh",
    "lossless",
    "hires",
    "jyeffect",
    "sky",
    "jymaster"
)

private val DOWNLOAD_YOUTUBE_AUDIO_QUALITIES = setOf(
    "low",
    "medium",
    "high",
    "very_high"
)

private val DOWNLOAD_BILI_AUDIO_QUALITIES = setOf(
    "low",
    "medium",
    "high",
    "lossless",
    "hires",
    "dolby"
)

fun normalizeDownloadNeteaseAudioQuality(value: String?): String {
    val normalized = value.orEmpty().trim().lowercase()
    return normalized.takeIf { it in DOWNLOAD_NETEASE_AUDIO_QUALITIES }
        ?: DEFAULT_DOWNLOAD_NETEASE_AUDIO_QUALITY
}

fun normalizeDownloadYouTubeAudioQuality(value: String?): String {
    val normalized = value.orEmpty().trim().lowercase()
    return normalized.takeIf { it in DOWNLOAD_YOUTUBE_AUDIO_QUALITIES }
        ?: DEFAULT_DOWNLOAD_YOUTUBE_AUDIO_QUALITY
}

fun normalizeDownloadBiliAudioQuality(value: String?): String {
    val normalized = value.orEmpty().trim().lowercase()
    return normalized.takeIf { it in DOWNLOAD_BILI_AUDIO_QUALITIES }
        ?: DEFAULT_DOWNLOAD_BILI_AUDIO_QUALITY
}

fun resolveDownloadAudioQualitySelection(
    followsPlaybackQuality: Boolean,
    playbackNeteaseQuality: String?,
    playbackYouTubeQuality: String?,
    playbackBiliQuality: String?,
    downloadNeteaseQuality: String?,
    downloadYouTubeQuality: String?,
    downloadBiliQuality: String?
): DownloadAudioQualitySelection {
    return if (followsPlaybackQuality) {
        DownloadAudioQualitySelection.normalized(
            neteaseQuality = playbackNeteaseQuality,
            youtubeQuality = playbackYouTubeQuality,
            biliQuality = playbackBiliQuality
        )
    } else {
        DownloadAudioQualitySelection.normalized(
            neteaseQuality = downloadNeteaseQuality,
            youtubeQuality = downloadYouTubeQuality,
            biliQuality = downloadBiliQuality
        )
    }
}

suspend fun resolveDownloadAudioQualitySelection(
    context: Context
): DownloadAudioQualitySelection {
    return runCatchingNonCancellation {
        val preferences = context.applicationContext.dataStore.data.first()
        val followsPlaybackQuality = preferences.valueOf(
            AutoSettingsSchema.download.downloadFollowPlaybackAudioQuality
        )
        resolveDownloadAudioQualitySelection(
            followsPlaybackQuality = followsPlaybackQuality,
            playbackNeteaseQuality = preferences[SettingsKeys.AUDIO_QUALITY],
            playbackYouTubeQuality = preferences[SettingsKeys.YOUTUBE_AUDIO_QUALITY],
            playbackBiliQuality = preferences[SettingsKeys.BILI_AUDIO_QUALITY],
            downloadNeteaseQuality = preferences.valueOf(
                AutoSettingsSchema.download.downloadNeteaseAudioQuality
            ),
            downloadYouTubeQuality = preferences.valueOf(
                AutoSettingsSchema.download.downloadYouTubeAudioQuality
            ),
            downloadBiliQuality = preferences.valueOf(
                AutoSettingsSchema.download.downloadBiliAudioQuality
            )
        )
    }.logFailure("DownloadQuality") { "Failed to read download quality settings, using default qualities" }.getOrElse {
        DownloadAudioQualitySelection.normalized(
            neteaseQuality = DEFAULT_DOWNLOAD_NETEASE_AUDIO_QUALITY,
            youtubeQuality = DEFAULT_DOWNLOAD_YOUTUBE_AUDIO_QUALITY,
            biliQuality = DEFAULT_DOWNLOAD_BILI_AUDIO_QUALITY
        )
    }
}

/** 用户要不要在下载前挑一次音质 */
suspend fun asksDownloadAudioQuality(context: Context): Boolean = runCatchingNonCancellation {
    context.applicationContext.dataStore.data.first().valueOf(AutoSettingsSchema.download.downloadAskAudioQuality)
}.logFailure("DownloadQuality") { "Failed to read the ask-before-download setting, not asking" }.getOrDefault(false)

fun readDownloadFollowPlaybackAudioQualityStartupValue(context: Context): Boolean {
    return readBootstrapSettingsSnapshotSync(context)
        .downloadFollowPlaybackAudioQuality
}

suspend fun setDownloadFollowPlaybackAudioQuality(
    context: Context,
    followsPlaybackQuality: Boolean
) {
    val appContext = context.applicationContext
    appContext.setAutoSetting(
        AutoSettingsSchema.download.downloadFollowPlaybackAudioQuality,
        followsPlaybackQuality
    )
    updateDownloadFollowPlaybackAudioQualityStartupValue(appContext, followsPlaybackQuality)
}

fun updateDownloadFollowPlaybackAudioQualityStartupValue(
    context: Context,
    followsPlaybackQuality: Boolean
) {
    updateBootstrapDownloadFollowPlaybackAudioQuality(
        context = context,
        followsPlaybackQuality = followsPlaybackQuality
    )
}

fun DownloadAudioQualitySelection.Companion.normalized(
    neteaseQuality: String?,
    youtubeQuality: String?,
    biliQuality: String?,
    modQualities: Map<String, String> = emptyMap()
): DownloadAudioQualitySelection {
    return DownloadAudioQualitySelection(
        neteaseQuality = normalizeDownloadNeteaseAudioQuality(neteaseQuality),
        youtubeQuality = normalizeDownloadYouTubeAudioQuality(youtubeQuality),
        biliQuality = normalizeDownloadBiliAudioQuality(biliQuality),
        modQualities = modQualities
    )
}
