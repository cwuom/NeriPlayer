package moe.ouom.neriplayer.platform.recognition.session

import moe.ouom.neriplayer.platform.recognition.RecognizedSong
import moe.ouom.neriplayer.platform.recognition.RecognizedTrack

enum class RecognitionPhase {
    IDLE,

    /** 设备开着，还没有声音 */
    WAITING,
    LISTENING,

    /** 声音够了，在等答复；读本地文件也算这一步 */
    MATCHING
}

enum class RecognitionProblem {
    NO_MATCH,
    SILENT_MICROPHONE,
    SILENT_SYSTEM,
    BUSY,
    UNAVAILABLE,
    CAPTURE_FAILED,
    FILE_UNREADABLE,
    PERMISSION_DENIED
}

data class SongRecognitionState(
    val phase: RecognitionPhase = RecognitionPhase.IDLE,
    /** 按把握从大到小排好 */
    val songs: List<RecognizedSong> = emptyList(),
    /** 认出来了但没有能播的版本 */
    val unplayable: RecognizedTrack? = null,
    val problem: RecognitionProblem? = null
) {
    val running: Boolean get() = phase != RecognitionPhase.IDLE
}
