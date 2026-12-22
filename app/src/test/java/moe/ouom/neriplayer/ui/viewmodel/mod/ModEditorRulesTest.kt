package moe.ouom.neriplayer.ui.viewmodel.mod

import java.io.File
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModEditorRulesTest {
    @Test
    fun everyNewModGetsItsOwnIdentity() {
        val template = File("../docs/mod/examples/safe-template.js").readText()
        val first = ModManifestParser.parse(newModSource(template, 1_800_000_000_000))
        val second = ModManifestParser.parse(newModSource(template, 1_800_000_001_000))
        assertNotEquals(first.id, second.id)
        assertTrue(first.id, first.id.startsWith("my."))
        assertEquals("the example address is not left behind", "", first.homepage)
        assertEquals(ModManifestParser.parse(template).permissions, first.permissions)
    }

    @Test
    fun errorsPointIntoTheModAndNotIntoTheRuntime() {
        assertEquals(12, scriptLine("TypeError: x is not a function\n    at get (neri.js:40)\n    at apply (mod.js:12:5)\n    at mod.js:90"))
        assertNull(scriptLine("out of memory"))
    }

    @Test
    fun minifiedScriptsAreNotOpened() {
        assertTrue(isEditable("const a = 1\n".repeat(1_000)))
        assertFalse(isEditable("a".repeat(4_001)))
        assertFalse(isEditable("const a = 1\n".repeat(30_000)))
    }
}
