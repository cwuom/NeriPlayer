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
import java.io.RandomAccessFile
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
        val resumed = part.length() > 0L
        if (fetchRest(part, remote, route, onProgress)) return
        // 开头那段可能是别的线路留下的错误内容，从头再下一次
        if (resumed && fetchRest(part, remote, route, onProgress)) return
        throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
    }

    /** 补齐还没下载的部分；内容对不上时删掉整个文件并返回 false */
    private suspend fun fetchRest(
        part: File,
        remote: KaraokeRemoteFile,
        route: ReleaseRoute,
        onProgress: (Long) -> Unit
    ): Boolean {
        val existing = part.length()
        if (existing < remote.sizeBytes) {
            requirePermitted()
            val context = currentCoroutineContext()
            request(route, existing) { response ->
                // 不支持续传的代理会从头给起，已经有的那段收到后略过
                val start = if (response.code == HTTP_PARTIAL_CONTENT) existing else 0L
                requireLength(response, remote.sizeBytes - start)
                response.body.byteStream().use { input ->
                    writeBody(input, part, start, remote.sizeBytes, context, onProgress)
                }
                if (part.length() != remote.sizeBytes) dropReceived(part, remote, existing)
            }
        }
        val intact = part.length() == remote.sizeBytes && sha256Of(part) == remote.sha256
        if (!intact) part.delete()
        return intact
    }

    /** 没有断线，长度却不对，多半是说明网页，或者代理没按要求续传；这次收到的不要，以前下载的留着 */
    private fun dropReceived(part: File, remote: KaraokeRemoteFile, existing: Long): Nothing {
        val isShort = part.length() < remote.sizeBytes
        try {
            RandomAccessFile(part, "rw").use { it.setLength(existing) }
        } catch (error: IOException) {
            throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
        }
        throw KaraokeInstallException(if (isShort) KaraokeInstallFailure.NETWORK else KaraokeInstallFailure.CORRUPTED)
    }

    /** 代理出错时可能正常返回一个说明网页，不能把它当成文件内容 */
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

    /** [start] 是收到的第一个字节在文件里的位置；[part] 里已经有的部分只读不写 */
    private fun writeBody(
        input: InputStream,
        part: File,
        start: Long,
        expectedBytes: Long,
        context: CoroutineContext,
        onProgress: (Long) -> Unit
    ) {
        val existing = part.length()
        var position = start
        var reported = start
        onProgress(existing)
        val output = try {
            FileOutputStream(part, true)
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
                val known = (existing - position).coerceIn(0L, read.toLong()).toInt()
                position += read
                try {
                    output.write(buffer, known, read - known)
                } catch (error: IOException) {
                    throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
                }
                // 比该有的还长，内容不对，不必再收
                if (position > expectedBytes) break
                if (position - reported >= PROGRESS_STEP_BYTES) {
                    reported = position
                    onProgress(maxOf(position, existing))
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
