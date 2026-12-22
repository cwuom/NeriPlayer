package moe.ouom.neriplayer.data.model.playback

// +6 dB 与旧版固定上限一致, 升级后默认听感不变
const val DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB = 6
val PLAYBACK_LOUDNESS_MAX_BOOST_DB_OPTIONS = listOf(0, 3, 6, 9, 12, 15)

const val DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB = 0
const val MIN_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB = -6
const val MAX_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB = 6

fun normalizePlaybackLoudnessMaxBoostDb(value: Int): Int {
    return value.takeIf(PLAYBACK_LOUDNESS_MAX_BOOST_DB_OPTIONS::contains)
        ?: DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB
}

fun normalizePlaybackLoudnessSourceOffsetDb(value: Int): Int {
    return value.coerceIn(
        MIN_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
        MAX_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB
    )
}

/** 分源基准偏移, Subsonic 是用户自己的曲库, 与本地文件共用一档 */
data class PlaybackLoudnessSourceOffsets(
    val neteaseDb: Int = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
    val bilibiliDb: Int = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
    val youtubeMusicDb: Int = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB,
    val localDb: Int = DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB
) {
    fun offsetDbFor(source: PlaybackAudioSource?): Int {
        val raw = when (source) {
            PlaybackAudioSource.NETEASE -> neteaseDb
            PlaybackAudioSource.BILIBILI -> bilibiliDb
            PlaybackAudioSource.YOUTUBE_MUSIC -> youtubeMusicDb
            PlaybackAudioSource.LOCAL, PlaybackAudioSource.SUBSONIC, PlaybackAudioSource.MOD -> localDb
            null -> DEFAULT_PLAYBACK_LOUDNESS_SOURCE_OFFSET_DB
        }
        return normalizePlaybackLoudnessSourceOffsetDb(raw)
    }
}
