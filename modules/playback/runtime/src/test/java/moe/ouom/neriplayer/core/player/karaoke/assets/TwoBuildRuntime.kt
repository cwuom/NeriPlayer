package moe.ouom.neriplayer.core.player.karaoke.assets

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 一台首选加速构建、标准构建次选的设备；两种构建的内容都由测试给出，可以真的装好 */
internal object TwoBuildRuntime {
    const val ABI = "arm64-v8a"
    private const val LIBRARY = "libexecutorch.so"

    val fastZip = zipOf("fast")
    val plainZip = zipOf("plain")
    val fastArchive = remote("fast.zip", fastZip)
    val plainArchive = remote("plain.zip", plainZip)

    private val fast = KaraokeRuntimeBuild("$ABI-sme", listOf(KaraokeRuntimeLibrary(LIBRARY, hash("fast".toByteArray()))), fastArchive)
    private val plain = KaraokeRuntimeBuild(ABI, listOf(KaraokeRuntimeLibrary(LIBRARY, hash("plain".toByteArray()))))
    val catalog = KaraokeRuntimeCatalog(mapOf(ABI to listOf(fast, plain)))
    val packages = mapOf(ABI to plainArchive)

    /** 只写文件，不校验：内容可以和内置哈希不同 */
    fun place(parent: File, directoryName: String, content: String) {
        File(parent, directoryName).apply { mkdirs() }.resolve(LIBRARY).writeText(content)
    }

    private fun remote(name: String, bytes: ByteArray) = KaraokeRemoteFile(name, bytes.size.toLong(), hash(bytes))

    private fun hash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun zipOf(content: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry(LIBRARY))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }
}
