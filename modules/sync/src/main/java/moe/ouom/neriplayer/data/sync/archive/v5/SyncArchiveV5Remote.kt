package moe.ouom.neriplayer.data.sync.archive.v5

import java.io.File
import java.security.MessageDigest
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveCodec
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Ref

/** 刚读到的远端 V5 归档。发布总是相对它计算，未变的部分只引用，不再编码和上传 */
internal class SyncArchiveV5Remote(
    val manifest: SyncArchiveV5Manifest, val base: List<SyncArchiveV4Ref>, val patch: List<SyncArchiveV4Ref>,
    val legacy: List<SyncArchiveV4Ref>, val pool: SyncLyricPoolIndex
) {
    /**
     * 补丁每次整份重传，基线偶尔重写一次；上限取两者的几何平均，长期的总上传量最小。
     * 约 550 KB 的基线对应 33 KB 的补丁。
     */
    val patchLimit: Long
        get() {
            val compressed = base.sumOf { it.compressedBytes.toLong() }
            return maxOf(MIN_PATCH_BYTES, Math.sqrt(TYPICAL_EDIT_BYTES * compressed).toLong()).coerceAtMost(compressed)
        }

    private companion object {
        const val MIN_PATCH_BYTES = 8L * 1024
        const val TYPICAL_EDIT_BYTES = 2048.0
    }
}

/** 本机留存的基线记录，按清单里的长度和哈希核对；损坏或属于别的基线时当作没有 */
internal class SyncRetainedRecords(private val file: File) {
    fun find(records: SyncArchiveV5Records, checkActive: () -> Unit): File? =
        file.takeIf { it.isFile && it.length() == records.rawBytes && digest(it, checkActive) == records.rawHash }

    fun adopt(source: File) {
        if (source != file) check(source.renameTo(file)) { "Unable to retain sync records" }
    }

    fun clear() {
        file.delete()
    }

    private fun digest(source: File, checkActive: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        source.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return SyncArchiveCodec.hex(digest.digest())
    }
}
