package moe.ouom.neriplayer.mod.store

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModRegistryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val registry by lazy { ModRegistry(ModStore(folder.root), scope) {} }
    private val old = InstalledMod(ModManifestParser.parse(ModTestHarness.neri("")), "old", enabled = true, grants = setOf("network", "storage"))

    @After
    fun stop() = scope.cancel()

    @Test
    fun aFailedUpdateKeepsWhatTheUserTookAwayMeanwhile() {
        val next = old.copy(sha256 = "new", grants = setOf("network", "storage", "ui.effect"))
        registry.put(old)
        val previous = registry.replace(old.id) { next }
        registry.change(old.id) { it.copy(enabled = false, grants = it.grants - "network") }
        registry.takeBack(next, previous)

        val now = registry.find(old.id)
        assertEquals("old", now?.sha256)
        assertEquals(false, now?.enabled)
        assertEquals(setOf("storage"), now?.grants)
    }

    @Test
    fun aFailedUpdateDoesNotShareItAgain() {
        val shared = old.copy(assisted = true, synced = setOf("likes", "plays"))
        val next = shared.copy(sha256 = "new")
        registry.put(shared)
        val previous = registry.replace(old.id) { next }
        registry.change(old.id) { it.copy(assisted = false, synced = it.synced - "plays") }
        registry.takeBack(next, previous)

        val now = registry.find(old.id)
        assertEquals("old", now?.sha256)
        assertEquals(false, now?.assisted)
        assertEquals(setOf("likes"), now?.synced)
    }

    @Test
    fun aFailedUpdateFromAnAiToolDoesNotShareIt() {
        val next = old.copy(sha256 = "new", assisted = true)
        registry.put(old)
        registry.takeBack(next, registry.replace(old.id) { next })
        assertEquals(false, registry.find(old.id)?.assisted)
    }

    @Test
    fun aFailedFirstInstallLeavesNothingBehind() {
        registry.takeBack(old, registry.replace(old.id) { old })
        assertNull(registry.find(old.id))
    }
}
