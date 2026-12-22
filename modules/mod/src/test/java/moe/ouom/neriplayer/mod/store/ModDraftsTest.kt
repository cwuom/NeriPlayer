package moe.ouom.neriplayer.mod.store

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModDraftsTest {
    @get:Rule
    val folder = TemporaryFolder()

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
        }
    }
}
