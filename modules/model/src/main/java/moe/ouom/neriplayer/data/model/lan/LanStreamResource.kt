package moe.ouom.neriplayer.data.model.lan

import kotlinx.serialization.Serializable

/** Identity of one immutable representation served by the host for the lifetime of a room */
@Serializable
data class LanStreamResource(
    val mediaId: String,
    val mimeType: String,
    val byteLength: Long? = null,
    val presentation: LanFileResource? = null,
    val qualityKey: String? = null,
    val sha256: String? = null
) {
    fun completeFile(): LanFileResource? {
        if (!valid()) return null
        val length = byteLength ?: return null
        val hash = sha256 ?: return null
        return LanFileResource(mediaId, hash, length, mimeType).takeIf { it.valid(MAX_AUDIO_BYTES) }
    }

    fun valid(): Boolean = ID.matches(mediaId) &&
        (mimeType.startsWith("audio/") || mimeType == "application/octet-stream") && mimeType.length <= 128 &&
        (byteLength == null || byteLength > 0) &&
        (qualityKey == null || qualityKey.length in 1..64) &&
        (sha256 == null || SHA256.matches(sha256))

    private companion object {
        val ID = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        val SHA256 = Regex("[a-f0-9]{64}")
        const val MAX_AUDIO_BYTES = 1024L * 1024 * 1024
    }
}
