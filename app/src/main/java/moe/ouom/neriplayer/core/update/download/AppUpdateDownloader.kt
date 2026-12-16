package moe.ouom.neriplayer.core.update.download

import java.io.File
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
import moe.ouom.neriplayer.core.update.delta.ApkDeltaPatcher
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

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
    private val patcher: ApkDeltaPatcher = ApkDeltaPatcher()
) : AppUpdatePackageSource {

    override suspend fun obtain(
        candidate: AppUpdateCandidate,
        base: File?,
        preferDelta: Boolean,
        onProgress: (AppUpdateProgress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val target = File(directory, candidate.apk.name)
        if (target.isFile && matches(target, candidate.apk)) {
            NPLogger.d(TAG, "复用已校验的安装包: ${target.name}")
            return@withContext target
        }
        clearDirectory()
        val delta = candidate.delta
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
                NPLogger.w(TAG, "增量更新失败，改为下载完整安装包: delta=${delta.name}", error)
            }
        }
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

    private suspend fun patch(
        candidate: AppUpdateCandidate,
        delta: AppUpdateDownload,
        base: File,
        target: File,
        onProgress: (AppUpdateProgress) -> Unit
    ): File {
        val patchFile = File(directory, delta.name)
        val partial = File(directory, target.name + PARTIAL_SUFFIX)
        try {
            download(delta, patchFile) { done -> onProgress(AppUpdateProgress(AppUpdateProgress.Stage.Download, done, delta.size, true)) }
            val context = currentCoroutineContext()
            patcher.apply(base, patchFile, partial, File(directory, WORK_DIRECTORY)) { fraction ->
                context.ensureActive()
                onProgress(AppUpdateProgress(AppUpdateProgress.Stage.Patch, delta.size, delta.size, true, fraction))
            }
            // 补丁头记录的目标与发布元数据必须一致，二者都校验过才接受
            if (!matches(partial, candidate.apk)) throw AppUpdateException(AppUpdateError.Verification, "Patched APK checksum mismatch")
            if (!partial.renameTo(target)) throw AppUpdateException(AppUpdateError.Storage, "Cannot move patched APK")
            NPLogger.i(TAG, "增量安装包合成并校验通过: ${target.name}")
            return target
        } finally {
            patchFile.delete()
            partial.delete()
            File(directory, WORK_DIRECTORY).deleteRecursively()
        }
    }

    private suspend fun download(download: AppUpdateDownload, destination: File, onBytes: (Long) -> Unit) {
        val partial = File(destination.path + PARTIAL_SUFFIX)
        val request = Request.Builder().url(download.url).header("User-Agent", userAgent).build()
        try {
            executeUntilWriterStops(client.newCall(request)) { response, cancelled ->
                writeVerified(response, download, partial, cancelled) { done -> if (!cancelled()) onBytes(done) }
            }
            if (!partial.renameTo(destination)) throw AppUpdateException(AppUpdateError.Storage, "Cannot move ${download.name}")
            NPLogger.i(TAG, "更新文件下载并校验通过: ${download.name}, size=${download.size}")
        } finally {
            partial.delete()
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
        cancelled: () -> Boolean,
        onBytes: (Long) -> Unit
    ) {
        // 资源已被新构建替换时提示重新检查，而不是反复下载失效的链接
        if (response.code == 404) throw AppUpdateException(AppUpdateError.NoRelease, "${download.name} is no longer published")
        if (!response.isSuccessful) throw AppUpdateException(AppUpdateError.Network, "HTTP ${response.code}")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        var reported = 0L
        partial.outputStream().buffered().use { output ->
            response.body.byteStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (cancelled()) throw IOException("Download cancelled")
                    done += count
                    if (done > download.size) throw AppUpdateException(AppUpdateError.Verification, "Download is larger than expected")
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                    if (done - reported >= PROGRESS_STEP_BYTES) {
                        reported = done
                        onBytes(done)
                    }
                }
            }
        }
        onBytes(done)
        if (done != download.size || digest.digest().toHex() != download.sha256) {
            throw AppUpdateException(AppUpdateError.Verification, "${download.name} checksum mismatch")
        }
    }

    private fun matches(file: File, download: AppUpdateDownload): Boolean =
        file.length() == download.size && ApkDeltaPatcher.sha256(file) == download.sha256

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "AppUpdate"
        private const val PARTIAL_SUFFIX = ".part"
        private const val WORK_DIRECTORY = "work"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 128 * 1024L
        private const val STALE_AFTER_MS = 24 * 60 * 60 * 1000L
    }
}
