package moe.ouom.neriplayer.mod.store

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingChanges
import moe.ouom.neriplayer.mod.pack.WorkingCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModDraftsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun pack(vararg files: Pair<String, String>) = WorkingCopy.of(ModPackage.of(files.associate { (path, text) -> path to text.toByteArray() }))

    private fun shown(copy: WorkingCopy) = copy.paths.sorted().joinToString { "$it=${copy.text(it)}" }

    @Test
    fun everyModKeepsItsOwnDraft() {
        val directory = File(folder.root, "drafts")
        val drafts = ModDrafts(directory)
        assertEquals(emptyList<ModDraft>(), drafts.unfinished())
        val (first, second) = ModDrafts.newKey(1_000) to ModDrafts.newKey(2_000)
        assertNull(drafts.read(first))
        drafts.write(first, "first")
        drafts.write(second, "second")
        drafts.write("com.example.a", "changed")
        drafts.write("new-player.lyrics", "an installed mod whose name starts the same")
        File(directory, "$first.js").setLastModified(20_000)
        File(directory, "$second.js").setLastModified(10_000)
        assertEquals("only mods that were never installed, the latest first", listOf("first", "second"), drafts.unfinished().map(ModDraft::source))
        assertEquals("changed", drafts.read("com.example.a"))
        drafts.delete("com.example.a")
        drafts.delete(first)
        assertNull(drafts.read("com.example.a"))
        assertEquals(listOf(second), drafts.unfinished().map(ModDraft::key))
    }

    @Test
    fun namesCannotLeaveTheFolder() {
        val drafts = ModDrafts(folder.root)
        listOf("../a.b", "new", "new-../a", "a", "").forEach { key ->
            assertThrows(key, IllegalArgumentException::class.java) { drafts.write(key, "x") }
            assertThrows(key, IllegalArgumentException::class.java) { drafts.write(key, pack("mod.js" to "x").changesFrom(null)) }
        }
    }

    @Test
    fun onlyWhatWasChangedIsKept() {
        val drafts = ModDrafts(folder.root)
        val installed = pack("mod.js" to "1", "lib/a.js" to "a", "lib/b.js" to "b", "assets/x.png" to "a large picture")
        val edited = installed.with("lib/a.js", "changed").without("lib/b.js").with("i18n/zh.json", "{}")
        drafts.write("com.example.a", edited.changesFrom(installed))
        val stored = folder.root.walk().filter(File::isFile).toList()
        assertEquals("two files and the list", 3, stored.size)
        assertFalse(stored.any { it.readText() == "a large picture" })
        assertEquals(shown(edited), shown(installed.with(checkNotNull(drafts.open("com.example.a")))))

        // 别处更新过这个模组：没动过的文件跟着新的走
        val updated = pack("mod.js" to "2", "lib/a.js" to "theirs", "lib/b.js" to "b", "assets/x.png" to "p")
        assertEquals("assets/x.png=p, i18n/zh.json={}, lib/a.js=changed, mod.js=2", shown(updated.with(checkNotNull(drafts.open("com.example.a")))))

        drafts.write("com.example.a", installed.with("mod.js", "again").changesFrom(installed))
        assertEquals("what is not needed any more is gone", 2, folder.root.walk().count(File::isFile))
        drafts.delete("com.example.a")
        assertNull(drafts.open("com.example.a"))
        assertEquals(emptyList<String>(), folder.root.list().orEmpty().toList())
    }

    @Test
    fun aScriptCanBecomeAPackageAndTheOtherWayRound() {
        val drafts = ModDrafts(folder.root)
        val key = ModDrafts.newKey(5)
        drafts.write(key, WorkingCopy.of(ModPackage.ofScript("one")).changesFrom(null))
        assertEquals("one file as before", "one", drafts.read(key))
        assertFalse(checkNotNull(drafts.open(key)).isPackage)
        drafts.write(key, pack("mod.js" to "two", "a.txt" to "x").changesFrom(null))
        assertNull(drafts.read(key))
        assertEquals("a.txt=x, mod.js=two", shown(WorkingCopy.of(checkNotNull(drafts.open(key)))))
        assertEquals(listOf("two"), drafts.unfinished().map(ModDraft::source))

        // 换形式时没来得及收拾就被关掉了
        val script = File(folder.root, "$key.js").apply { writeText("three") }
        val index = File(folder.root, "$key.pack/index")
        script.setLastModified(index.lastModified() + 10_000)
        assertEquals("the later one counts", "three", checkNotNull(drafts.open(key)).files.getValue(PackPaths.ENTRY).text)
        index.setLastModified(script.lastModified() + 10_000)
        assertTrue(checkNotNull(drafts.open(key)).isPackage)
        drafts.write(key, WorkingChanges(false, emptyMap()))
        assertNull("nothing was changed after all", drafts.open(key))
        assertEquals(emptyList<ModDraft>(), drafts.unfinished())
    }

    @Test
    fun aBrokenWriteLeavesTheEarlierDraft() {
        val drafts = ModDrafts(folder.root, maxBytes = 2_000)
        drafts.write("com.example.a", pack("mod.js" to "good", "lib/a.js" to "a").changesFrom(null))
        val large = pack("mod.js" to "good", "assets/x.bin" to "x".repeat(3_000))
        assertThrows(IOException::class.java) { drafts.write("com.example.a", large.changesFrom(null)) }
        val home = File(folder.root, "com.example.a.pack")
        // 内容写好了，表还没来得及换
        File(home, "0".repeat(64)).writeText("half")
        assertEquals("lib/a.js=a, mod.js=good", shown(WorkingCopy.of(checkNotNull(drafts.open("com.example.a")))))
        home.listFiles().orEmpty().first { it.name != "index" && it.readText() == "a" }.writeText("damaged")
        assertEquals("the rest is still there", setOf("mod.js"), checkNotNull(drafts.open("com.example.a")).files.keys)
        File(home, "index").appendText("\n+ ${"0".repeat(64)} ../../escape.js\n+ ../x a.js")
        assertEquals(setOf("mod.js"), checkNotNull(drafts.open("com.example.a")).files.keys)
        File(home, "index").writeText("something else")
        assertNull(drafts.open("com.example.a"))
    }
}
