package moe.ouom.neriplayer.data.sync.webdav

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.api.sync.webdav.WebDavApiClient
import moe.ouom.neriplayer.api.sync.webdav.WebDavArchiveLease
import moe.ouom.neriplayer.data.model.sync.transport.WebDavArchiveEntry

/**
 * 一次操作期间看到的远端归档对象。
 *
 * 对象名就是内容哈希，写入后不再变化：本机完整读取并核对过一次后记下 ETag，
 * 之后目录列表里的 ETag 没变就沿用本机缓存，不再逐个下载。没有记录或列表不可用时照旧下载核对。
 */
internal class WebDavArchiveObjects(
    private val client: WebDavApiClient,
    private val manifestUrl: String,
    private val lease: WebDavArchiveLease?,
    private val receipts: Map<String, String>
) {
    private var listing: Result<List<WebDavArchiveEntry>>? = null
    private var etags = emptyMap<String, String>()
    private val verified = ConcurrentHashMap<String, String>()
    val reused = AtomicInteger()
    val downloaded = AtomicInteger()

    /** 核对缓存的回调不能挂起，目录要提前读好，取消同步才能立刻断开这次请求；读不到时全部照旧下载 */
    suspend fun loadETags() {
        if (receipts.isEmpty()) return
        val listed = if (lease == null) null else listed(lease).getOrNull()
        etags = listed?.associate { it.path to it.etag } ?: client.listArchiveETags(manifestUrl, lease).getOrDefault(emptyMap())
    }

    /** 清理无引用对象用的严格列表，与核对共用同一次请求 */
    suspend fun entries(): List<WebDavArchiveEntry> = listed(checkNotNull(lease)).getOrThrow()

    private suspend fun listed(lease: WebDavArchiveLease): Result<List<WebDavArchiveEntry>> =
        listing ?: client.listArchiveFiles(lease).also { listing = it }

    fun verifyCached(path: String): Boolean {
        val expected = receipts[path] ?: return false
        if (etags[path] != expected) return false
        verified[path] = expected
        reused.incrementAndGet()
        return true
    }

    suspend fun fetch(path: String): Result<ByteArray> =
        client.getArchiveFileContent(WebDavApiClient.buildSiblingFileUrl(manifestUrl, path), lease).map { snapshot ->
            snapshot.version.etag?.let { verified[path] = it }
            downloaded.incrementAndGet()
            snapshot.content
        }

    /** 只在整份归档读取并核对成功后调用 */
    fun verifiedReceipts(paths: Set<String>): Map<String, String> = verified.filterKeys { it in paths }
}
