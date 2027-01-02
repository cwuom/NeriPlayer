package moe.ouom.neriplayer.data.model.playback.spatial

import kotlinx.serialization.Serializable

/** 校准以后再凭耳朵微调的：人声齿音那一段和更高的那一段各亮多少分贝，负的更柔和 */
@Serializable
data class EarTuning(val presence: Float = 0f, val treble: Float = 0f) {
    val valid: Boolean get() = presence in -MOST..MOST && treble in -MOST..MOST

    companion object {
        /** 出题最多调到 3，文件里写得再大也不认 */
        private const val MOST = 6f
    }
}
