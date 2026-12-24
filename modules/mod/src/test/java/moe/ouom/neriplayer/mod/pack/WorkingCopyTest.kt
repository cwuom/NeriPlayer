package moe.ouom.neriplayer.mod.pack

import moe.ouom.neriplayer.mod.manifest.ManifestException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkingCopyTest {
    private val entry = "/**\n * @neri 1\n * @id com.example.a\n * @name A\n */\n"
    private val installed = WorkingCopy.of(ModPackage.of(mapOf("mod.js" to entry.toByteArray(), "lib/a.js" to "a".toByteArray(), "assets/x.png" to byteArrayOf(1, 2))))

    @Test
    fun sizesAreThoseOfTheWrittenFile() {
        for (text in listOf("", "abc", "é", "中文", "🎵 a", "\uD83C\uDFB5\uD83C\uDFB5")) {
            assertEquals(text, text.toByteArray().size.toLong(), WorkingFile(text).size)
            assertTrue(WorkingFile(text).isSame(WorkingFile(text.toByteArray())))
        }
        assertFalse(WorkingFile("a").isSame(null))
        assertFalse(WorkingFile("a").isSame(WorkingFile("b")))
        assertFalse(WorkingFile(byteArrayOf(1)).isSame(WorkingFile(byteArrayOf(2))))
    }

    @Test
    fun whatWasWrittenBecomesAPackage() {
        val written = installed.with("lib/b.js", "export default 1").moved("lib/a.js", "lib/c.js").moved("nothing", "x")
        assertEquals(setOf("mod.js", "lib/b.js", "lib/c.js", "assets/x.png"), written.paths)
        val code = written.toPackage()
        assertEquals(code.sha256, written.sha256)
        assertEquals(code.sizes, written.sizes)
        assertEquals("a", code.text("lib/c.js"))
        assertEquals(setOf("lib/b.js", "lib/c.js"), written.importable().orEmpty().keys)
        assertThrows(ManifestException::class.java) { written.with("lib/a.exe", "").toPackage() }
        assertThrows(ManifestException::class.java) { written.without("mod.js").toPackage() }
    }

    @Test
    fun changesCanBePutOnTopAgain() {
        assertTrue(installed.changesFrom(installed).isEmpty)
        val written = installed.with("lib/a.js", "b").without("assets/x.png")
        val changes = written.changesFrom(installed)
        assertEquals(setOf("lib/a.js"), changes.files.keys)
        assertEquals(setOf("assets/x.png"), changes.removed)
        assertTrue(installed.with(changes).isSame(written))
        assertFalse(installed.isSame(written))
        assertEquals(3, installed.changesFrom(null).files.size)
        assertEquals("back to what it was", 0, written.with("lib/a.js", "a").changesFrom(installed).files.size)
    }

    @Test
    fun aSingleScriptStaysOne() {
        val single = WorkingCopy.of(ModPackage.ofScript(entry))
        assertFalse(single.toPackage().isPackage)
        assertEquals(entry, single.toPackage().script)
        val pack = single.asPackage()
        assertSame(pack, pack.asPackage())
        assertTrue(pack.toPackage().isPackage)
        assertFalse("the entry becomes a module", single.isSame(pack))
        assertTrue(WorkingCopy.of(pack.changesFrom(null)).isSame(pack))
    }

    @Test
    fun filesForTheComputerAreLeftOutWhenItComesBack() {
        val exported = installed.toPackage().toArchive(mapOf("neri-mod.d.ts" to "declare", "jsconfig.json" to "{}"))
        val back = ModPackage.read(exported)
        assertEquals(installed.sha256, back.sha256)
        assertEquals(emptyList<String>(), back.skipped)
    }
}
