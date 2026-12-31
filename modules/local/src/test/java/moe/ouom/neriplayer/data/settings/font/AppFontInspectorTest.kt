package moe.ouom.neriplayer.data.settings.font

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

class AppFontInspectorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `detects valid TrueType and OpenType fonts including variable fonts and wght axis`() {
        val staticTtf = buildSfntHeader(tag = 0x00010000, tables = listOf("cmap", "head", "name"))
        val macTtfWithWght = buildSfntWithFvar(tag = 0x74727565, fvarAxes = listOf("wght"))
        val staticOtf = buildSfntHeader(tag = 0x4F54544F, tables = listOf("CFF ", "head"))
        val variableOtfWithWght = buildSfntWithFvar(tag = 0x4F54544F, fvarAxes = listOf("opsz", "wght"))
        val variableOtfWithoutWght = buildSfntWithFvar(tag = 0x4F54544F, fvarAxes = listOf("opsz", "wdth"))

        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.TRUETYPE, isVariableFont = false, hasWeightAxis = false)),
            AppFontInspector.inspectFontBytes(staticTtf)
        )
        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.TRUETYPE, isVariableFont = true, hasWeightAxis = true)),
            AppFontInspector.inspectFontBytes(macTtfWithWght)
        )
        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.OPENTYPE, isVariableFont = false, hasWeightAxis = false)),
            AppFontInspector.inspectFontBytes(staticOtf)
        )
        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.OPENTYPE, isVariableFont = true, hasWeightAxis = true)),
            AppFontInspector.inspectFontBytes(variableOtfWithWght)
        )
        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.OPENTYPE, isVariableFont = true, hasWeightAxis = false)),
            AppFontInspector.inspectFontBytes(variableOtfWithoutWght)
        )
    }

    @Test
    fun `detects fvar wght axis even when fvar table sits past 16KB header window`() {
        val largeVariableFile = temporaryFolder.newFile("variable_far_fvar.otf").apply {
            writeBytes(buildSfntWithFvar(tag = 0x4F54544F, fvarAxes = listOf("wght"), paddingBeforeFvar = 20 * 1024))
        }
        val nonWghtVariableFile = temporaryFolder.newFile("variable_far_opsz.ttf").apply {
            writeBytes(buildSfntWithFvar(tag = 0x00010000, fvarAxes = listOf("opsz"), paddingBeforeFvar = 20 * 1024))
        }

        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.OPENTYPE, isVariableFont = true, hasWeightAxis = true)),
            AppFontInspector.inspectFontFile(largeVariableFile)
        )
        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.TRUETYPE, isVariableFont = true, hasWeightAxis = false)),
            AppFontInspector.inspectFontFile(nonWghtVariableFile)
        )
    }

    @Test
    fun `rejects unsupported containers malformed headers and invalid length bounds`() {
        assertEquals(
            AppFontInspectResult.InvalidFont,
            AppFontInspector.inspectFontBytes(byteArrayOf(0, 1, 2))
        )
        assertEquals(
            AppFontInspectResult.InvalidFont,
            AppFontInspector.inspectFontBytes(buildSfntHeader(tag = 0x00010000, tables = listOf("head")), length = -1)
        )
        assertEquals(
            AppFontInspectResult.InvalidFont,
            AppFontInspector.inspectFontBytes(buildSfntHeader(tag = 0x00010000, tables = listOf("head")), length = 999)
        )
        assertEquals(
            AppFontInspectResult.UnsupportedFormat,
            AppFontInspector.inspectFontBytes(buildSfntHeader(tag = 0x74746366, tables = listOf("head")))
        )
        assertEquals(
            AppFontInspectResult.UnsupportedFormat,
            AppFontInspector.inspectFontBytes(buildSfntHeader(tag = 0x774F4646, tables = listOf("head")))
        )
        assertEquals(
            AppFontInspectResult.UnsupportedFormat,
            AppFontInspector.inspectFontBytes(buildSfntHeader(tag = 0x774F4632, tables = listOf("head")))
        )
        assertEquals(
            AppFontInspectResult.InvalidFont,
            AppFontInspector.inspectFontBytes(buildSfntHeader(tag = 0x00010000, tables = emptyList()))
        )
        val truncated = buildSfntHeader(tag = 0x00010000, tables = listOf("head", "name")).copyOf(20)
        assertEquals(
            AppFontInspectResult.InvalidFont,
            AppFontInspector.inspectFontBytes(truncated)
        )
    }

    @Test
    fun `inspects font files and handles missing or empty files safely`() {
        val validFile = temporaryFolder.newFile("demo.ttf").apply {
            writeBytes(buildSfntHeader(tag = 0x00010000, tables = listOf("head", "name")))
        }
        val emptyFile = temporaryFolder.newFile("empty.ttf")
        val missingFile = File(temporaryFolder.root, "missing.ttf")

        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.TRUETYPE, isVariableFont = false)),
            AppFontInspector.inspectFontFile(validFile)
        )
        assertEquals(AppFontInspectResult.InvalidFont, AppFontInspector.inspectFontFile(emptyFile))
        assertEquals(AppFontInspectResult.InvalidFont, AppFontInspector.inspectFontFile(missingFile))
    }

    @Test
    fun `validates supported extensions rejects known non-font extensions and normalizes display names`() {
        assertTrue(AppFontInspector.isSupportedExtension("TTF"))
        assertTrue(AppFontInspector.isSupportedExtension("otf"))
        assertFalse(AppFontInspector.isSupportedExtension("ttc"))
        assertFalse(AppFontInspector.isSupportedExtension(null))

        assertEquals("ttf", AppFontInspector.extensionOfFontName("LXGWWenKai.TTF"))
        assertEquals("otf", AppFontInspector.extensionOfFontName("SourceHanSans.otf"))
        assertNull(AppFontInspector.extensionOfFontName("Archive.zip"))
        assertNull(AppFontInspector.extensionOfFontName("NoExtension"))

        assertTrue(AppFontInspector.hasRejectedExtension("collection.ttc"))
        assertTrue(AppFontInspector.hasRejectedExtension("webfont.woff2"))
        assertTrue(AppFontInspector.hasRejectedExtension("archive.zip"))
        assertFalse(AppFontInspector.hasRejectedExtension("LXGWWenKai.TTF"))
        assertFalse(AppFontInspector.hasRejectedExtension("SourceHanSans.otf"))
        assertFalse(AppFontInspector.hasRejectedExtension("NoExtension"))
        assertFalse(AppFontInspector.hasRejectedExtension("Source Han Sans v1.2"))

        assertEquals(
            "MyFont.ttf",
            AppFontInspector.normalizeFontDisplayName("../secret/path\\MyFont.ttf\u0000", "ttf")
        )
        assertEquals(
            "custom.otf",
            AppFontInspector.normalizeFontDisplayName("   ", "otf")
        )
        assertEquals(
            "custom.ttf",
            AppFontInspector.normalizeFontDisplayName(null, "invalid")
        )
        val longName = "A".repeat(200) + ".ttf"
        assertEquals(120, AppFontInspector.normalizeFontDisplayName(longName, "ttf").length)
    }

    @Test
    fun `readFully does not truncate when stream transiently returns zero`() {
        val expected = byteArrayOf(1, 2, 3, 4, 5, 6)
        val stream = ZeroReturningInputStream(expected)
        val buffer = ByteArray(expected.size)

        val count = AppFontInspector.readFully(stream, buffer)

        assertEquals(expected.size, count)
        assertEquals(expected.toList(), buffer.toList())
    }

    companion object {
        internal fun buildSfntHeader(tag: Int, tables: List<String>): ByteArray {
            val out = ByteArrayOutputStream()
            writeInt32(out, tag)
            writeUInt16(out, tables.size)
            writeUInt16(out, 0)
            writeUInt16(out, 0)
            writeUInt16(out, 0)
            for (table in tables) {
                val tagBytes = table.padEnd(4, ' ').take(4).toByteArray(Charsets.US_ASCII)
                out.write(tagBytes)
                writeInt32(out, 0)
                writeInt32(out, 0)
                writeInt32(out, 0)
            }
            return out.toByteArray()
        }

        internal fun buildSfntWithFvar(
            tag: Int,
            fvarAxes: List<String>,
            paddingBeforeFvar: Int = 0
        ): ByteArray {
            val tables = listOf("head", "fvar")
            val directoryEnd = 12 + tables.size * 16
            val fvarOffset = directoryEnd + paddingBeforeFvar
            val fvarPayload = buildFvarTable(fvarAxes)

            val out = ByteArrayOutputStream()
            writeInt32(out, tag)
            writeUInt16(out, tables.size)
            writeUInt16(out, 0)
            writeUInt16(out, 0)
            writeUInt16(out, 0)

            out.write("head".toByteArray(Charsets.US_ASCII))
            writeInt32(out, 0)
            writeInt32(out, 0)
            writeInt32(out, 0)

            out.write("fvar".toByteArray(Charsets.US_ASCII))
            writeInt32(out, 0)
            writeInt32(out, fvarOffset)
            writeInt32(out, fvarPayload.size)

            if (paddingBeforeFvar > 0) {
                out.write(ByteArray(paddingBeforeFvar))
            }
            out.write(fvarPayload)
            return out.toByteArray()
        }

        private fun buildFvarTable(axes: List<String>): ByteArray {
            val out = ByteArrayOutputStream()
            writeUInt16(out, 1) // majorVersion
            writeUInt16(out, 0) // minorVersion
            writeUInt16(out, 16) // axesArrayOffset
            writeUInt16(out, 2) // reserved
            writeUInt16(out, axes.size) // axisCount
            writeUInt16(out, 20) // axisSize
            writeUInt16(out, 0) // instanceCount
            writeUInt16(out, 0) // instanceSize
            for (axis in axes) {
                out.write(axis.padEnd(4, ' ').take(4).toByteArray(Charsets.US_ASCII))
                out.write(ByteArray(16))
            }
            return out.toByteArray()
        }

        private fun writeUInt16(out: ByteArrayOutputStream, value: Int) {
            out.write((value ushr 8) and 0xFF)
            out.write(value and 0xFF)
        }

        private fun writeInt32(out: ByteArrayOutputStream, value: Int) {
            out.write((value ushr 24) and 0xFF)
            out.write((value ushr 16) and 0xFF)
            out.write((value ushr 8) and 0xFF)
            out.write(value and 0xFF)
        }
    }

    private class ZeroReturningInputStream(private val data: ByteArray) : InputStream() {
        private var pos = 0
        private var zeroReturned = false

        override fun read(): Int {
            if (pos >= data.size) return -1
            return data[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            if (!zeroReturned) {
                zeroReturned = true
                return 0
            }
            val count = minOf(len, 2, data.size - pos)
            System.arraycopy(data, pos, b, off, count)
            pos += count
            return count
        }
    }
}
