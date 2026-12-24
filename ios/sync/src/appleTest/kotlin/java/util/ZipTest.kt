package moe.ouom.neriplayer.kmp.jdk

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ZipTest {
    /** 全是零的几百万字节只压成几 KB，输入一次就读完，输出要分很多次取 */
    private val contents = mapOf(
        "empty" to ByteArray(0),
        "text.json" to "[1,2,3]".encodeToByteArray(),
        "zeros.bin" to ByteArray(4 * 1024 * 1024 + 1),
        "repeated.txt" to "同一句话说很多遍。".repeat(20_000).encodeToByteArray(),
        "noise.bin" to Random(7).nextBytes(300_000)
    )

    private fun InputStream.inPieces(size: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val piece = ByteArray(size)
        while (true) {
            val read = read(piece, 0, size)
            if (read < 0) return out.toByteArray()
            out.write(piece, 0, read)
        }
    }

    private fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { target -> GZIPOutputStream(target).use { it.write(bytes, 0, bytes.size) } }.toByteArray()

    private fun zip(): ByteArray = ByteArrayOutputStream().also { target ->
        ZipOutputStream(target).use { zip ->
            contents.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes, 0, bytes.size)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    @Test
    fun everythingComesBackHoweverSmallThePieces() {
        for ((name, bytes) in contents) for (piece in listOf(997, 8 * 1024, 1024 * 1024)) {
            assertContentEquals(bytes, GZIPInputStream(ByteArrayInputStream(gzip(bytes))).use { it.inPieces(piece) }, "$name in pieces of $piece")
        }
    }

    @Test
    fun archivesAreReadFromTheFrontAndByName() {
        val packed = zip()
        ZipInputStream(ByteArrayInputStream(packed)).use { zip ->
            for ((name, bytes) in contents) {
                assertEquals(name, zip.nextEntry?.name)
                assertContentEquals(bytes, zip.inPieces(4096), name)
            }
            assertNull(zip.nextEntry)
        }
        val file = File(platform.Foundation.NSTemporaryDirectory(), "zip-" + java.io.randomName())
        file.writeBytes(packed)
        try {
            ZipFile(file).use { zip ->
                for ((name, bytes) in contents) assertContentEquals(bytes, zip.getInputStream(zip.getEntry(name)!!).use { it.readBytes() }, name)
                assertNull(zip.getEntry("missing"))
            }
        } finally {
            file.delete()
        }
    }

    /** 真的缺了一截时仍然要报错，不能当成读完了 */
    @Test
    fun aFileThatEndsTooEarlyIsAnError() {
        for (name in listOf("zeros.bin", "noise.bin")) {
            val packed = gzip(contents.getValue(name))
            assertFailsWith<EOFException>(name) { GZIPInputStream(ByteArrayInputStream(packed.copyOf(packed.size / 2))).use { it.inPieces(8192) } }
        }
    }
}
