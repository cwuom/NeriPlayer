package moe.ouom.neriplayer.mod.authoring.icon

import java.io.File
import moe.ouom.neriplayer.mod.authoring.script.ScriptApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModGlyphTest {
    /** 弹窗里写图标的名字，补全和说明里列出来的要和图标库一致 */
    @Test
    fun theNamesOfferedInDialogsAreTheGlyphs() {
        val api = ScriptApi.parse(File(System.getProperty("neri.mod.assets"), "api.json").readText())
        assertEquals(listOf("mod") + glyphs().map { it.key }, api.words("#icons").map { it.name })
        val types = File(System.getProperty("neri.mod.assets"), "neri-mod.d.ts").readText().substringAfter("type IconName =").substringBefore("\n\n")
        assertEquals(glyphs().map { it.key }, Regex("'(\\w+)'").findAll(types).map { it.groupValues[1] }.toList())
    }

    @Test
    fun everyGlyphIsUsableAndHasItsOwnName() {
        val glyphs = glyphs()
        assertTrue(glyphs.size > 60)
        for (names in listOf(glyphs.map { it.key }, glyphs.map { it.zh }, glyphs.map { it.en })) assertEquals(names.size, names.toSet().size)
        for (glyph in glyphs) for (path in listOf(glyph.outline, glyph.solid)) {
            assertNotNull(glyph.key, SvgPath.parse(path))
            assertTrue("${glyph.key} fits into the header", path.length <= 4096)
            assertTrue("${glyph.key} can go between quotes", path.all { it.isLetterOrDigit() || it in " .-" })
        }
    }

    @Test
    fun searchKnowsBothLanguages() {
        fun found(query: String) = glyphs().filter { it.matches(query) }.map { it.key }
        assertEquals(listOf("Headphones"), found(" 耳机"))
        assertEquals(listOf("DarkMode"), found("moon"))
        assertTrue(found("").size > 60)
        assertEquals(emptyList<String>(), found("nothing like this"))
    }

    companion object {
        fun glyphs(): List<ModGlyph> = ModGlyph.parse(File(System.getProperty("neri.mod.assets"), "glyphs.json").readText())
    }
}
