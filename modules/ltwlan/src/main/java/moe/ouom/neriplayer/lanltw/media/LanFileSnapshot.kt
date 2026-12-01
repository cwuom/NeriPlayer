package moe.ouom.neriplayer.lanltw.media

import android.os.StatFs
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lan.LanLocalMedia

/** Immutable private copy. The owner releases it after all active readers close. */
data class LanFileSnapshot(val file: File, val sha256: String, val byteLength: Long) {
    companion object {
        suspend fun create(directory: File, open: () -> InputStream): LanFileSnapshot =
            create(directory, LanLocalMedia.MAX_BYTES, open)

        suspend fun create(directory: File, maxBytes: Long, open: () -> InputStream): LanFileSnapshot =
            create(directory, maxBytes, open) { input, buffer -> input.read(buffer) }

        internal suspend fun <T : Closeable> create(directory: File, maxBytes: Long, open: () -> T,
            read: suspend (T, ByteArray) -> Int): LanFileSnapshot {
            val id = UUID.randomUUID().toString()
            val partial = File(directory, "$id.part")
            val complete = File(directory, "$id.media")
            try {
                return withContext(Dispatchers.IO) {
                check(directory.isDirectory || directory.mkdirs()) { "LOCAL_STORAGE" }
                val digest = MessageDigest.getInstance("SHA-256")
                var length = 0L
                open().use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = read(input, buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            length += count
                            check(length <= maxBytes) { "MEMORY_LIMIT" }
                            // 临时文件只用现有可用空间，不驱逐其他缓存
                            check(StatFs(directory.absolutePath).availableBytes >= count + RESERVED_BYTES) { "LOCAL_STORAGE" }
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                }
                check(length > 0) { "AUDIO_FORMAT" }
                currentCoroutineContext().ensureActive()
                check(partial.renameTo(complete)) { "LOCAL_STORAGE" }
                LanFileSnapshot(complete, digest.digest().joinToString("") { "%02x".format(it) }, length)
                }
            } catch (error: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) { partial.delete(); complete.delete() }
                throw error
            }
        }
        private const val RESERVED_BYTES = 16L * 1024 * 1024
    }
}
