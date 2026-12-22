package moe.ouom.neriplayer.data.sync.archive

import java.io.Closeable
import java.io.File
import java.io.InputStream
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.sync.archive.v5.SyncArchiveV5Remote
import moe.ouom.neriplayer.data.sync.archive.v5.SyncLyricPoolReader

/** 归档里的旧歌词来源；receipt 标识内容，本机据此只恢复一次 */
internal class SyncLoadedLegacy(
    val receipt: String,
    val records: Long,
    val rawBytes: Long,
    val file: File,
    val original: SyncLegacyLyricSource? = null
)

/** V5 归档留给下一次发布的部分：远端目录和已解包的基线 */
internal class SyncLoadedRemote(val archive: SyncArchiveV5Remote, val base: File)

/** 已下载并校验完整性的归档，各协议在这里统一成同一种记录流 */
internal class SyncLoadedArchive(
    val header: SyncData,
    val recordCount: Long,
    val rawDataBytes: Long,
    val paths: Set<String>,
    val main: () -> InputStream,
    val legacy: SyncLoadedLegacy?,
    private val workspace: SyncArchiveWorkspace,
    private val pool: SyncLyricPoolReader? = null,
    private val poolFiles: Closeable? = null,
    val remote: SyncLoadedRemote? = null
) : Closeable {
    val lyrics: SyncRecordLyrics get() = pool ?: SyncRecordLyrics

    override fun close() {
        try { poolFiles?.close() } finally { workspace.close() }
    }
}
