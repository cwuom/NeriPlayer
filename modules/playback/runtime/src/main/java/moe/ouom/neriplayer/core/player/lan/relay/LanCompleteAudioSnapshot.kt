package moe.ouom.neriplayer.core.player.lan.relay

import android.os.StatFs
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** 完整音频只写入会话私有文件，确认长度和摘要后才允许发布 */
internal data class LanCompleteAudioSnapshot(val file: File, val sha256: String, val byteLength: Long) : Closeable {
    override fun close() { file.delete() }

    companion object {
        suspend fun create(
            directory: File,
            expectedLength: Long?,
            open: () -> InputStream,
            cancelSource: () -> Unit,
            onProgress: (Long, Long?) -> Unit = { _, _ -> },
            availableBytes: () -> Long = { StatFs(directory.absolutePath).availableBytes },
        ): LanCompleteAudioSnapshot = coroutineScope {
            if (expectedLength != null && expectedLength <= 0) throw IOException("AUDIO_FORMAT")
            if (expectedLength != null && expectedLength > MAX_BYTES) throw IOException("MEMORY_LIMIT")
            suspendCancellableCoroutine { continuation ->
                val reading = AtomicReference<InputStream?>()
                continuation.invokeOnCancellation {
                    // 关闭上游请求和本次游标，取消不等待阻塞读取自行超时
                    runCatching(cancelSource)
                    runCatching { reading.getAndSet(null)?.close() }
                }
                launch(Dispatchers.IO) {
                    try {
                        val snapshot = copy(directory, expectedLength, open, reading, onProgress, availableBytes)
                        continuation.resume(snapshot) { _, discarded, _ -> discarded.close() }
                    } catch (failure: Throwable) {
                        continuation.resumeWithException(failure)
                    }
                }
            }
        }

        private suspend fun copy(
            directory: File,
            expectedLength: Long?,
            open: () -> InputStream,
            reading: AtomicReference<InputStream?>,
            onProgress: (Long, Long?) -> Unit,
            availableBytes: () -> Long,
        ): LanCompleteAudioSnapshot {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("LOCAL_STORAGE")
            val partial = try { File.createTempFile("lan-complete-", ".part", directory) }
            catch (failure: IOException) { throw IOException("LOCAL_STORAGE", failure) }
            val complete = File(directory, partial.name.removeSuffix(".part") + ".media")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var length = 0L
                onProgress(0, expectedLength)
                open().use { input ->
                    reading.set(input)
                    try {
                        currentCoroutineContext().ensureActive()
                        val output = try { partial.outputStream() }
                        catch (failure: IOException) { throw IOException("LOCAL_STORAGE", failure) }
                        output.use {
                            val buffer = ByteArray(BUFFER_BYTES)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count == 0) throw IOException("LOCAL_TRANSFER")
                                val next = length + count
                                if (next > MAX_BYTES) throw IOException("MEMORY_LIMIT")
                                if (expectedLength != null && next > expectedLength) throw IOException("SOURCE_CHANGED")
                                if (availableBytes() - RESERVED_BYTES < count) throw IOException("LOCAL_STORAGE")
                                try { output.write(buffer, 0, count) }
                                catch (failure: IOException) { throw IOException("LOCAL_STORAGE", failure) }
                                digest.update(buffer, 0, count)
                                length = next
                                onProgress(length, expectedLength)
                            }
                            try { output.fd.sync() }
                            catch (failure: IOException) { throw IOException("LOCAL_STORAGE", failure) }
                        }
                    } finally { reading.compareAndSet(input, null) }
                }
                if (length == 0L) throw IOException("AUDIO_FORMAT")
                if (expectedLength != null && length != expectedLength) throw IOException("SOURCE_CHANGED")
                currentCoroutineContext().ensureActive()
                if (!partial.renameTo(complete)) throw IOException("LOCAL_STORAGE")
                onProgress(length, length)
                return LanCompleteAudioSnapshot(complete,
                    digest.digest().joinToString("") { "%02x".format(it) }, length)
            } catch (failure: Throwable) {
                partial.delete()
                complete.delete()
                throw failure
            }
        }

        private const val BUFFER_BYTES = 32 * 1024
        private const val RESERVED_BYTES = 16L * 1024 * 1024
        private const val MAX_BYTES = 1024L * 1024 * 1024
    }
}
