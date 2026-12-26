package moe.ouom.neriplayer.core.player.karaoke.assets

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.CoroutineContext

private const val HTTP_PARTIAL_CONTENT = 206
private const val HTTP_NOT_FOUND = 404
private const val HTTP_RANGE_NOT_SATISFIABLE = 416
private const val MAX_TEXT_BYTES = 512 * 1024
private const val READ_BUFFER_BYTES = 1 shl 16
private const val PROGRESS_STEP_BYTES = 256L * 1024

internal class KaraokeInstallException(
    val failure: KaraokeInstallFailure,
    cause: Throwable? = null
) : Exception(failure.name, cause)

/**
 * 从发布页取文件；大文件写到 .part，下次从断点继续。[permitted] 变为 false 时停下，和断网一样处理
 *
 * [proxies] 是用户开启的第三方 GitHub 代理，它们给的内容都要对得上校验值才会用
 */
internal class KaraokeDownloader(
    private val client: OkHttpClient,
    proxies: Flow<List<GitHubProxy>> = flowOf(emptyList()),
    private val permitted: () -> Boolean = { true }
) {
    private val routes = ReleaseRoutes(proxies)

    /** [sha256] 写死在应用里，只用来核对代理给的内容；直接从 GitHub 取到的照常使用 */
    suspend fun fetchText(url: String, sha256: String): String = withContext(Dispatchers.IO) {
        routes.firstWorking(url) { route ->
            request(route, resumeFrom = 0L) { response ->
                val body = response.body.byteStream().use { it.readNBytesCompat(MAX_TEXT_BYTES + 1) }
                val trusted = route.proxy == null || sha256Of(body) == sha256
                if (body.size > MAX_TEXT_BYTES || !trusted) throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
                body.toString(Charsets.UTF_8)
            }
        }
    }

    /** 下载并校验；成功返回时 part 就是完整且校验通过的文件 */
    suspend fun download(url: String, remote: KaraokeRemoteFile, part: File, onProgress: (Long) -> Unit) =
        withContext(Dispatchers.IO) {
            part.parentFile?.mkdirs()
            if (part.length() > remote.sizeBytes) part.delete()
            // 中途断开换到下一条线路时，接着已有的部分下载
            routes.firstWorking(url) { route -> complete(part, remote, route, onProgress) }
            onProgress(remote.sizeBytes)
        }

    private suspend fun complete(part: File, remote: KaraokeRemoteFile, route: ReleaseRoute, onProgress: (Long) -> Unit) {
        val existing = part.length()
        if (existing < remote.sizeBytes) {
            requirePermitted()
            val context = currentCoroutineContext()
            request(route, existing) { response ->
                val resumed = existing > 0L && response.code == HTTP_PARTIAL_CONTENT
                requireLength(response, if (resumed) remote.sizeBytes - existing else remote.sizeBytes)
                response.body.byteStream().use { input ->
                    writeBody(input, part, resumed, remote.sizeBytes, context, onProgress)
                }
            }
        }
        val intact = part.length() == remote.sizeBytes && sha256Of(part) == remote.sha256
        if (!intact) {
            part.delete()
            throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
        }
    }

    /** 代理出错时可能正常返回一个说明网页，不能拿它盖掉已经下载的部分 */
    private fun requireLength(response: Response, expected: Long) {
        val length = response.body.contentLength()
        if (length >= 0L && length != expected) throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
    }

    private fun requirePermitted() {
        if (!permitted()) throw KaraokeInstallException(KaraokeInstallFailure.NETWORK)
    }

    private suspend fun <T> request(route: ReleaseRoute, resumeFrom: Long, read: (Response) -> T): T = coroutineScope {
        val builder = Request.Builder().url(route.url)
        if (resumeFrom > 0L) builder.header("Range", "bytes=$resumeFrom-")
        val call = client.newCall(builder.build())
        // 读写会阻塞当前线程，由另一个协程在取消或者代理被关掉的那一刻中断它，网络卡住时也能马上停下
        val interrupter = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                routes.awaitWithdrawal(route)
            } finally {
                call.cancel()
            }
        }
        try {
            execute(call, read)
        } catch (error: IOException) {
            ensureActive()
            throw KaraokeInstallException(KaraokeInstallFailure.NETWORK, error)
        } finally {
            interrupter.cancel()
        }
    }

    private fun <T> execute(call: Call, read: (Response) -> T): T = call.execute().use { response ->
        when {
            response.code == HTTP_NOT_FOUND -> throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
            // 本地的半截文件比服务器上的还长，说明文件换过了，下次从头下载
            response.code == HTTP_RANGE_NOT_SATISFIABLE -> throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
            !response.isSuccessful -> throw KaraokeInstallException(KaraokeInstallFailure.NETWORK)
            else -> read(response)
        }
    }

    private fun writeBody(
        input: InputStream,
        part: File,
        append: Boolean,
        expectedBytes: Long,
        context: CoroutineContext,
        onProgress: (Long) -> Unit
    ) {
        var written = if (append) part.length() else 0L
        var reported = written
        onProgress(written)
        val output = try {
            FileOutputStream(part, append)
        } catch (error: IOException) {
            throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
        }
        output.use {
            val buffer = ByteArray(READ_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                // 取消之后不再写入，续传的任务可能已经在用同一个文件
                context.ensureActive()
                if (read < 0) break
                written += read
                // 比该有的还长，内容不对，写完以后的校验会把它删掉
                if (written > expectedBytes) break
                try {
                    output.write(buffer, 0, read)
                } catch (error: IOException) {
                    throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
                }
                if (written - reported >= PROGRESS_STEP_BYTES) {
                    reported = written
                    onProgress(written)
                    requirePermitted()
                }
            }
        }
    }
}

/** 最多读 limit 个字节；minSdk 28 上没有 InputStream.readNBytes */
internal fun InputStream.readNBytesCompat(limit: Int): ByteArray {
    val buffer = ByteArray(limit)
    var total = 0
    while (total < limit) {
        val read = read(buffer, total, limit - total)
        if (read < 0) break
        total += read
    }
    return buffer.copyOf(total)
}
