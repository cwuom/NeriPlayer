package moe.ouom.neriplayer.data.sync.archive.budget

/**
 * V5 的容量按真正常驻内存的内容计算：元数据和不重复的歌词正文各有上限。
 *
 * 上限取自进程堆的总大小而不是瞬时空闲量，同一台设备的结果稳定，不会因后台占用忽好忽坏。
 */
internal data class SyncArchiveExpandedLimits(val metadata: SyncArchiveMetadataLimits, val lyricBytes: Long) {
    init { require(lyricBytes > 0) { "Invalid sync lyric budget" } }

    companion object {
        private const val MIB = 1024L * 1024
        private const val MAX_OBJECTS = 1_048_576L

        fun forHeap(maxMemory: Long = Runtime.getRuntime().maxMemory()): SyncArchiveExpandedLimits {
            val share = (maxMemory / 4).coerceIn(48 * MIB, 128 * MIB)
            return SyncArchiveExpandedLimits(SyncArchiveMetadataLimits(share, MAX_OBJECTS), share)
        }
    }
}
