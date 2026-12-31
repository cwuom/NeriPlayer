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

class AppFontInspectorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `detects valid TrueType and OpenType fonts including variable fonts`() {
        val staticTtf = buildSfntHeader(tag = 0x00010000, tables = listOf("cmap", "head", "name"))
        val macTtf = buildSfntHeader(tag = 0x74727565, tables = listOf("head", "fvar"))
        val staticOtf = buildSfntHeader(tag = 0x4F54544F, tables = listOf("CFF ", "head"))
        val variableOtf = buildSfntHeader(tag = 0x4F54544F, tables = listOf("CFF2", "fvar"))

        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.TRUETYPE, isVariableFont = false)),
            AppFontInspector.inspectFontBytes(staticTtf)
        )
        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.TRUETYPE, isVariableFont = true)),
            AppFontInspector.inspectFontBytes(macTtf)
        )
        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.OPENTYPE, isVariableFont = false)),
            AppFontInspector.inspectFontBytes(staticOtf)
        )
        assertEquals(
            AppFontInspectResult.Valid(AppFontInspection(AppFontFormat.OPENTYPE, isVariableFont = true)),
            AppFontInspector.inspectFontBytes(variableOtf)
        )
    }

    @Test
    fun `rejects unsupported containers and malformed headers`() {
        assertEquals(
            AppFontInspectResult.UnsupportedFormat,
            AppFontInspector.inspectFontBytes(byteArrayOf(0, 1, 2))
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
    fun `validates supported extensions and normalizes display names`() {
        assertTrue(AppFontInspector.isSupportedExtension("TTF"))
        assertTrue(AppFontInspector.isSupportedExtension("otf"))
        assertFalse(AppFontInspector.isSupportedExtension("ttc"))
        assertFalse(AppFontInspector.isSupportedExtension(null))

        assertEquals("ttf", AppFontInspector.extensionOfFontName("LXGWWenKai.TTF"))
        assertEquals("otf", AppFontInspector.extensionOfFontName("SourceHanSans.otf"))
        assertNull(AppFontInspector.extensionOfFontName("Archive.zip"))
        assertNull(AppFontInspector.extensionOfFontName("NoExtension"))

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
}
