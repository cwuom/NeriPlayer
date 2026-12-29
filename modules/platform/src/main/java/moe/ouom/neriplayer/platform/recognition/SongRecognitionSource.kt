package moe.ouom.neriplayer.platform.recognition

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.match.IMPORT_SCORE_HIGH
import moe.ouom.neriplayer.platform.playlistimport.match.IMPORT_SCORE_MEDIUM
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchConfidence
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip

/**
 * 一家听歌识曲服务。
 *
 * 接入新的一家只要实现它并交给 [SongRecognizer]；认出来的歌不在本应用能播的平台上也没关系，
 * 只填歌名歌手，[SongRecognizer] 会去网易云和 B 站把歌找回来。
 */
interface SongRecognitionSource {
    val id: String

    /** 没听出来返回空列表；没得到答复时抛异常，被限流抛 [RecognitionBusyException]，已经认出的歌也放在里面 */
    suspend fun recognize(clip: RecognitionClip): List<RecognizedTrack>
}

/** 对方嫌请求太频繁；[found] 是被拒绝之前已经认出来的歌 */
class RecognitionBusyException(
    cause: Throwable,
    val found: List<RecognizedTrack> = emptyList()
) : IOException(cause.message, cause)

/** 某一家认出来的歌 */
data class RecognizedTrack(
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val coverUrl: String? = null,
    /** 有多大把握，0 到 100 */
    val confidence: Int,
    /** 识别服务自己就是网易云时，这里直接是能播的歌，不必再搜 */
    val neteaseSong: SongItem? = null
)

/** 一首能播的识别结果 */
data class RecognizedSong(
    val song: SongItem,
    val platform: ImportMatchSource,
    val confidence: Int,
    /** 哪几家认出了这首歌 */
    val recognizedBy: Set<String>
) {
    val key: String get() = listOfNotNull(platform.name, song.id, song.subAudioId).joinToString(":")

    val level: ImportMatchConfidence
        get() = when {
            confidence >= IMPORT_SCORE_HIGH -> ImportMatchConfidence.HIGH
            confidence >= IMPORT_SCORE_MEDIUM -> ImportMatchConfidence.MEDIUM
            else -> ImportMatchConfidence.LOW
        }
}

/** 越靠前越要紧 */
enum class RecognitionFailure {
    /** 对方嫌请求太频繁，马上再试只会延长限制 */
    BUSY,
    UNAVAILABLE
}

data class RecognitionOutcome(
    /** 按把握从大到小排好 */
    val songs: List<RecognizedSong> = emptyList(),
    /** 认出来了，但网易云和 B 站都没找到能播的版本；[songs] 不为空时不用管它 */
    val unplayable: List<RecognizedTrack> = emptyList(),
    /** 有来源没给答复，几种都有时以限流为准；[songs] 不为空时也可能有值 */
    val failure: RecognitionFailure? = null
)
