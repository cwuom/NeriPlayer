package moe.ouom.neriplayer.data.model.playback.spatial

import kotlinx.serialization.Serializable

/** 校准以后再凭耳朵微调的：人声齿音那一段、更高的那一段和低音各响多少分贝，负的更柔和、更轻 */
@Serializable
data class EarTuning(val presence: Float = 0f, val treble: Float = 0f, val bass: Float = 0f) {
    val valid: Boolean get() = listOf(presence, treble, bass).all { it in -MOST..MOST }

    companion object {
        /** 出题最多调到 3，文件里写得再大也不认 */
        private const val MOST = 6f
    }
}
