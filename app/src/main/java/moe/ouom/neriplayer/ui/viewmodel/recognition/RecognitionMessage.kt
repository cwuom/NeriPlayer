package moe.ouom.neriplayer.ui.viewmodel.recognition

import android.content.res.Resources
import androidx.annotation.StringRes
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.platform.recognition.RecognizedTrack
import moe.ouom.neriplayer.platform.recognition.session.RecognitionProblem
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionState

/** 没有歌可以放时说明原因，页面和通知用的是同一句话；主动停下来时没有什么可说的 */
internal fun SongRecognitionState.message(resources: Resources): String? =
    problem?.let { resources.getString(it.messageRes()) }
        ?: unplayable?.takeIf { songs.isEmpty() }?.let {
            resources.getString(R.string.song_recognition_unplayable, it.nameWithArtist())
        }

private fun RecognizedTrack.nameWithArtist(): String =
    listOf(title, artist).filter(String::isNotBlank).joinToString(" - ")

@StringRes
private fun RecognitionProblem.messageRes(): Int = when (this) {
    RecognitionProblem.NO_MATCH -> R.string.song_recognition_no_match
    RecognitionProblem.SILENT_MICROPHONE -> R.string.song_recognition_silent_microphone
    RecognitionProblem.SILENT_SYSTEM -> R.string.song_recognition_silent_system
    RecognitionProblem.BUSY -> R.string.song_recognition_busy
    RecognitionProblem.UNAVAILABLE -> R.string.song_recognition_unavailable
    RecognitionProblem.CAPTURE_FAILED -> R.string.song_recognition_capture_failed
    RecognitionProblem.FILE_UNREADABLE -> R.string.song_recognition_file_unreadable
    RecognitionProblem.PERMISSION_DENIED -> R.string.song_recognition_permission
}
