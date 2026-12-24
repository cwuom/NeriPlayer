package moe.ouom.neriplayer.data.local.media.curation

/** 音频文件自身携带的词图状态；只描述嵌入标签，不包含侧载 `.lrc` 或 Covers 目录 */
data class LocalEmbeddedAssetState(
    val embeddedLyricBytes: Int,
    val embeddedCoverBytes: Int,
    val fileSizeBytes: Long?,
    val audioExtension: String?
) {
    val hasEmbeddedLyrics: Boolean
        get() = embeddedLyricBytes > 0

    val hasEmbeddedCover: Boolean
        get() = embeddedCoverBytes > 0
}

/** 嵌入封面的目标尺寸；车机与蓝牙常见解码上限在 500~1000 之间，原图只建议给大屏设备 */
enum class EmbeddedCoverSizePreset(val maxEdgePx: Int?) {
    COMPACT(500),
    STANDARD(1000),
    ORIGINAL(null)
}

data class PreparedEmbeddedCover(
    val reference: String,
    val byteSize: Int,
    val width: Int,
    val height: Int
)

/** [newlyCreated] 表示文件由这次提交创建，写入失败且没有其他歌曲引用时可以删除 */
data class CommittedEmbeddedCover(val reference: String, val newlyCreated: Boolean)
