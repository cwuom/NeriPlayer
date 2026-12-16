package moe.ouom.neriplayer.platform.playlistimport.match

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading

enum class ImportMatchSource {
    NETEASE,
    BILIBILI
}

enum class ImportMatchConfidence {
    HIGH,
    MEDIUM,
    LOW
}

const val IMPORT_SCORE_HIGH = 85
const val IMPORT_SCORE_MEDIUM = 70

/**
 * 版本对不上（要原曲给了现场，要现场给了原曲）的候选最高只到这里：
 * 时长、专辑、搜索排名这些加分再多，也只是「待确认」，够不着网易云的采用线。
 */
const val IMPORT_VERSION_MISMATCH_CEILING = IMPORT_SCORE_MEDIUM - 1

/** 文本里写了歌手、B 站视频的标题和 UP 主却都对不上时的分数上限：同名不同人的歌只能待确认 */
const val IMPORT_UNCONFIRMED_ARTIST_CEILING = IMPORT_SCORE_MEDIUM - 1

/** 网易云候选达到这个分数就直接采用，不再去 B 站找 */
const val IMPORT_NETEASE_ACCEPT_SCORE = 72

/** B 站候选达到这个分数才顶替分数偏低的网易云候选 */
const val IMPORT_BILI_ACCEPT_SCORE = 62

/** 低于这个分数的候选不会被自动选中，只留给用户手动挑 */
const val IMPORT_MIN_CANDIDATE_SCORE = 45

data class ImportMatchCandidate(
    val song: SongItem,
    val source: ImportMatchSource,
    val score: Int,
    /** 命中的那种读法：整理后的歌名与歌手 */
    val reading: PlaylistImportReading,
    /** 来自文本里的歌曲链接或 id，不是搜索出来的 */
    val direct: Boolean = false
) {
    val confidence: ImportMatchConfidence
        get() = when {
            direct || score >= IMPORT_SCORE_HIGH -> ImportMatchConfidence.HIGH
            score >= IMPORT_SCORE_MEDIUM -> ImportMatchConfidence.MEDIUM
            else -> ImportMatchConfidence.LOW
        }

    /** 候选的身份：来源不同算不同，同一个视频的不同分 P 也算不同 */
    val key: String get() = listOfNotNull(source.name, song.id, song.subAudioId).joinToString(":")
}

data class ImportMatchResult(
    val entry: PlaylistImportEntry,
    val best: ImportMatchCandidate?,
    /** 按推荐程度排好的全部候选，[best] 在其中 */
    val candidates: List<ImportMatchCandidate> = emptyList(),
    /** 网易云搜索失败（限流、断网），结果只来自 B 站 */
    val neteaseUnavailable: Boolean = false,
    val biliUnavailable: Boolean = false
) {
    /** 把握不大的匹配默认不勾选，留给用户确认 */
    val selectedByDefault: Boolean
        get() = best != null && best.confidence != ImportMatchConfidence.LOW
}
