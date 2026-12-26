package moe.ouom.neriplayer.core.update.download

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.AppUpdateCandidate
import moe.ouom.neriplayer.core.update.AppUpdateDownload
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.delta.ApkDeltaException
import moe.ouom.neriplayer.core.update.delta.ApkDeltaPatchFile
import moe.ouom.neriplayer.core.update.delta.ApkDeltaPatcher
import moe.ouom.neriplayer.core.update.delta.ApkDeltaTarget
import moe.ouom.neriplayer.core.update.route.GitHubAccess
import moe.ouom.neriplayer.core.update.route.GitHubEndpoint
import moe.ouom.neriplayer.core.update.route.isRateLimited
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response

internal fun AppUpdateDownload.matches(file: File): Boolean =
    file.length() == size && ApkDeltaPatcher.sha256(file) == sha256

internal data class AppUpdateProgress(
    val stage: Stage,
    val completedBytes: Long,
    val totalBytes: Long,
    val usingDelta: Boolean,
    val patchFraction: Float = 0f
) {
    enum class Stage { Download, Patch }

    val fraction: Float
        get() = when (stage) {
            Stage.Download -> if (totalBytes > 0) completedBytes.toFloat() / totalBytes else 0f
            Stage.Patch -> patchFraction
        }
}

internal fun interface AppUpdatePackageSource {
    suspend fun obtain(
        candidate: AppUpdateCandidate,
        base: File?,
        preferDelta: Boolean,
        onProgress: (AppUpdateProgress) -> Unit
    ): File
}

/**
 * Produces a verified APK for [AppUpdateCandidate]: a patched one when a delta matches the
 * installed APK, otherwise the full download. Every file is checked against the release SHA-256.
 */
internal class AppUpdateDownloader(
    private val client: OkHttpClient,
    private val directory: File,
    private val userAgent: String,
    private val patcher: ApkDeltaPatcher = ApkDeltaPatcher(),
    private val access: GitHubAccess = GitHubAccess(),
    private val freeSpace: (File) -> Long = File::getUsableSpace
) : AppUpdatePackageSource {

    override suspend fun obtain(
        candidate: AppUpdateCandidate,
        base: File?,
        preferDelta: Boolean,
        onProgress: (AppUpdateProgress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val target = cacheFile(candidate.apk)
        if (target.isFile && candidate.apk.matches(target)) {
            NPLogger.d(TAG, "复用已校验的安装包: ${target.name}")
            return@withContext target
        }
        clearDirectory()
        val delta = candidate.delta?.takeIf { hasRoomFor(it.size + candidate.apk.size) }
        if (preferDelta && delta != null && base != null) {
            try {
                return@withContext patch(candidate, delta, base, target, onProgress)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                // 取消下载时 OkHttp 也会抛 IOException，此时不能误判为补丁失败
                ensureActive()
                NPLogger.w(TAG, "增量更新失败，改为下载完整安装包: delta=${delta.name}", error)
            } catch (error: AppUpdateException) {
                ensureActive()
                // 连增量包都写不下，再下更大的完整安装包只会白费流量
                if (error.error == AppUpdateError.Storage) throw error
                NPLogger.w(TAG, "增量更新失败，改为下载完整安装包: delta=${delta.name}", error)
            }
        }
        // 增量更新失败要花一会儿，期间别的下载可能占了空间
        if (!hasRoomFor(candidate.apk.size)) throw AppUpdateException(AppUpdateError.Storage, "Not enough space for ${candidate.apk.size} bytes")
        onProgress(AppUpdateProgress(AppUpdateProgress.Stage.Download, 0L, candidate.apk.size, false))
        download(candidate.apk, target) { done -> onProgress(AppUpdateProgress(AppUpdateProgress.Stage.Download, done, candidate.apk.size, false)) }
        target
    }

    /** 启动时清理：超过一天的安装包和任何中断留下的临时文件都没有继续保留的价值 */
    fun clearStale(now: Long = System.currentTimeMillis()) {
        directory.listFiles()?.forEach { file ->
            if (file.isDirectory || file.name.endsWith(PARTIAL_SUFFIX) || now - file.lastModified() > STALE_AFTER_MS) {
                file.deleteRecursively()
            }
        }
    }

    fun clearDirectory() {
        directory.listFiles()?.forEach(File::deleteRecursively)
    }

    private fun hasRoomFor(bytes: Long): Boolean = freeSpace(directory) - SPARE_BYTES >= bytes

    /** 文件名和大小来自发布信息，经代理取得时可能被改过；不能指到更新缓存外面，也不能把存储写满 */
    private fun cacheFile(download: AppUpdateDownload): File {
        if (download.size !in 1..MAX_PACKAGE_BYTES) throw AppUpdateException(AppUpdateError.InvalidMetadata, "Impossible size: ${download.size}")
        if (!PLAIN_FILE_NAME.matches(download.name)) throw AppUpdateException(AppUpdateError.InvalidMetadata, "Unsafe file name")
        return File(directory, download.name)
    }

    private suspend fun patch(
        candidate: AppUpdateCandidate,
        delta: AppUpdateDownload,
        base: File,
        target: File,
        onProgress: (AppUpdateProgress) -> Unit
    ): File {
        val patchFile = cacheFile(delta)
        val partial = File(directory, target.name + PARTIAL_SUFFIX)
        try {
            download(delta, patchFile) { done -> onProgress(AppUpdateProgress(AppUpdateProgress.Stage.Download, done, delta.size, true)) }
            requireApplicable(ApkDeltaPatchFile.read(patchFile), candidate.apk)
            val context = currentCoroutineContext()
            patcher.apply(base, patchFile, partial, File(directory, WORK_DIRECTORY)) { fraction ->
                context.ensureActive()
                onProgress(AppUpdateProgress(AppUpdateProgress.Stage.Patch, delta.size, delta.size, true, fraction))
            }
            // 补丁头记录的目标与发布元数据必须一致，二者都校验过才接受
            if (!candidate.apk.matches(partial)) throw AppUpdateException(AppUpdateError.Verification, "Patched APK checksum mismatch")
            if (!partial.renameTo(target)) throw AppUpdateException(AppUpdateError.Storage, "Cannot move patched APK")
            NPLogger.i(TAG, "增量安装包合成并校验通过: ${target.name}")
            return target
        } finally {
            patchFile.delete()
            partial.delete()
            File(directory, WORK_DIRECTORY).deleteRecursively()
        }
    }

    /** 合成要写多少由补丁自己写明，要先和发布信息对上，并且放得下 */
    private fun requireApplicable(plan: ApkDeltaPatchFile, apk: AppUpdateDownload) {
        if (plan.target != ApkDeltaTarget(apk.size, apk.sha256)) throw ApkDeltaException("Patch is for another APK")
        if (!hasRoomFor(plan.expandedBaseSize + apk.size)) throw ApkDeltaException("Not enough space to apply the patch")
    }

    private suspend fun download(download: AppUpdateDownload, destination: File, onBytes: (Long) -> Unit) {
        val partial = File(destination.path + PARTIAL_SUFFIX)
        try {
            access.file(download.url, download.apiUrl) { endpoint ->
                NPLogger.d(TAG, "下载更新文件: ${download.name}, host=${endpoint.url.host}, proxied=${endpoint.isProxied}")
                transfer(endpoint, download, partial, onBytes)
            }
            if (!partial.renameTo(destination)) throw AppUpdateException(AppUpdateError.Storage, "Cannot move ${download.name}")
            NPLogger.i(TAG, "更新文件下载并校验通过: ${download.name}, size=${download.size}")
        } finally {
            partial.delete()
        }
    }

    /** 中途断线换到下一条线路时接着已有的部分下载；接起来校验不过就在这条线路上从头再下一次 */
    private suspend fun transfer(
        endpoint: GitHubEndpoint,
        download: AppUpdateDownload,
        partial: File,
        onBytes: (Long) -> Unit
    ) {
        val received = partial.length().takeIf { it in 1 until download.size } ?: 0L
        try {
            fetch(endpoint, download, partial, received, onBytes)
        } catch (error: AppUpdateException) {
            if (error.error != AppUpdateError.Verification || received == 0L) throw error
            NPLogger.w(TAG, "续传的文件校验不过，从头下载: ${download.name}, resumedFrom=$received")
            fetch(endpoint, download, partial, 0L, onBytes)
        }
    }

    private suspend fun fetch(
        endpoint: GitHubEndpoint,
        download: AppUpdateDownload,
        partial: File,
        received: Long,
        onBytes: (Long) -> Unit
    ) {
        val request = endpoint.request(userAgent)
        if (received > 0) request.header("Range", "bytes=$received-")
        try {
            executeUntilWriterStops(client.newCall(request.build())) { response, cancelled ->
                writeVerified(response, download, partial, received, cancelled) { done -> if (!cancelled()) onBytes(done) }
            }
        } catch (error: AppUpdateException) {
            // 内容不对的文件不能留给下一条线路接着下载
            if (error.error == AppUpdateError.Verification) {
                partial.delete()
                onBytes(0L)
            }
            throw error
        }
    }

    /**
     * 取消时立即断开连接，但要等 OkHttp 回调里的写入真正退出后才返回：
     * 否则调用方删掉临时文件、释放文件锁之后，写入线程还可能继续写文件或上报进度
     */
    private suspend fun executeUntilWriterStops(call: Call, write: (Response, () -> Boolean) -> Unit) {
        val cancelled = AtomicBoolean(false)
        val finished = CompletableDeferred<Throwable?>()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                finished.complete(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val error = try {
                    response.use { write(it, cancelled::get) }
                    null
                } catch (error: Exception) {
                    error
                }
                finished.complete(error)
            }
        })
        val error = try {
            finished.await()
        } catch (cancellation: CancellationException) {
            cancelled.set(true)
            call.cancel()
            withContext(NonCancellable) { finished.await() }
            throw cancellation
        }
        if (error != null) throw error
    }

    private fun writeVerified(
        response: Response,
        download: AppUpdateDownload,
        partial: File,
        received: Long,
        cancelled: () -> Boolean,
        onBytes: (Long) -> Unit
    ) {
        // 资源已被新构建替换时提示重新检查，而不是反复下载失效的链接
        if (response.code == 404) throw AppUpdateException(AppUpdateError.NoRelease, "${download.name} is no longer published")
        if (response.code == HTTP_RANGE_NOT_SATISFIABLE) {
            throw AppUpdateException(AppUpdateError.Verification, "Cannot resume ${download.name}")
        }
        if (response.isRateLimited()) throw AppUpdateException(AppUpdateError.RateLimited)
        if (!response.isSuccessful) throw AppUpdateException(AppUpdateError.Network, "HTTP ${response.code}")
        // 服务器不支持续传时会从头返回整个文件
        val offset = if (response.code == HTTP_PARTIAL && received > 0) received else 0L
        val digest = MessageDigest.getInstance("SHA-256")
        val ensureWanted = { if (cancelled()) throw IOException("Download cancelled") }
        if (offset > 0) {
            partial.forEachBlock { bytes, count ->
                ensureWanted()
                digest.update(bytes, 0, count)
            }
        }
        var done = offset
        var reported = offset
        val output = storing { FileOutputStream(partial, offset > 0).buffered() }
        try {
            response.body.byteStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    ensureWanted()
                    done += count
                    if (done > download.size) throw AppUpdateException(AppUpdateError.Verification, "Download is larger than expected")
                    digest.update(buffer, 0, count)
                    storing { output.write(buffer, 0, count) }
                    if (done - reported >= PROGRESS_STEP_BYTES) {
                        reported = done
                        onBytes(done)
                    }
                }
            }
            storing { output.flush() }
        } finally {
            runCatching { output.close() }
        }
        onBytes(done)
        if (done != download.size || digest.digest().toHex() != download.sha256) {
            throw AppUpdateException(AppUpdateError.Verification, "${download.name} checksum mismatch")
        }
    }

    /** 空间不足等写入失败也是 IOException，不能当成网络不通 */
    private inline fun <T> storing(write: () -> T): T = try {
        write()
    } catch (error: IOException) {
        throw AppUpdateException(AppUpdateError.Storage, error.message, error)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "AppUpdate"
        private val PLAIN_FILE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._+-]*")
        private const val PARTIAL_SUFFIX = ".part"
        private const val WORK_DIRECTORY = "work"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 128 * 1024L
        private const val HTTP_PARTIAL = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        // 现在的安装包约 24 MB，留出十倍余量
        private const val MAX_PACKAGE_BYTES = 256L shl 20
        // 留给应用自己的设置、曲库和系统安装时用
        private const val SPARE_BYTES = 64L shl 20
        private const val STALE_AFTER_MS = 24 * 60 * 60 * 1000L
    }
}
