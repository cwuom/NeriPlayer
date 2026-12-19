package moe.ouom.neriplayer.core.player.karaoke.assets

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

private const val MAX_IMPORT_BYTES = 512L * 1024 * 1024
private const val COPY_BUFFER_BYTES = 1 shl 16
private val ZipMagic = byteArrayOf('P'.code.toByte(), 'K'.code.toByte())

/** 用户手动选中的一个文件 */
internal class KaraokeImportSource(val open: () -> InputStream?)

/** 选中文件的临时副本 */
internal class ImportedFile(val file: File, val sha256: String, val zip: Boolean)

/** 存副本时顺便算好校验值；关闭时把副本全部删掉 */
internal class ImportCopies(private val store: KaraokeAssetStore) : AutoCloseable {
    private var count = 0

    /** 大得不像模型的文件返回 null */
    fun add(input: InputStream): ImportedFile? {
        val target = store.newImportFile(count++)
        val digest = MessageDigest.getInstance("SHA-256")
        var head = ByteArray(0)
        var total = 0L
        target.outputStream().use { output ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (total == 0L) head = buffer.copyOf(minOf(read, ZipMagic.size))
                total += read
                if (total > MAX_IMPORT_BYTES) return null
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        return ImportedFile(target, sha256, head.contentEquals(ZipMagic))
    }

    override fun close() = store.clearImports()
}

/**
 * 把选中的文件各存一份副本交给 [install]，结束后删掉
 * @throws KaraokeInstallException 存不下或读不了
 */
internal suspend fun <T> KaraokeAssetStore.withImports(
    sources: List<KaraokeImportSource>,
    install: ImportCopies.(List<ImportedFile>) -> T
): T = ImportCopies(this).use { copies ->
    try {
        val picked = sources.mapNotNull { source ->
            currentCoroutineContext().ensureActive()
            source.open()?.use(copies::add)
        }
        copies.install(picked)
    } catch (error: IOException) {
        throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
    }
}
