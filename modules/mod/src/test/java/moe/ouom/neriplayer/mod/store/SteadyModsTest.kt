package moe.ouom.neriplayer.mod.store

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SteadyModsTest {
    private val installed = MutableStateFlow(emptyList<InstalledMod>())
    private val seen = mutableListOf<List<String?>>()
    private val blank = InstalledMod(ModManifestParser.parse(ModTestHarness.neri("")), "1", enabled = true)
    private val music = named("音乐")

    private fun named(name: String) = blank.copy(contributions = ModContributions(source = ModSourceSpec(name, methods = listOf("playlists"))))

    /** 记下每一次界面能看到的来源 */
    private fun TestScope.watch() {
        backgroundScope.launch { installed.withoutGaps(testTimeSource).collect { mods -> seen += mods.map { it.contributions.source?.name } } }
        runCurrent()
    }

    private fun TestScope.change(vararg mods: InstalledMod) {
        installed.value = mods.toList()
        runCurrent()
    }

    @Test
    fun anUpdateNeverShowsTheModWithoutItsContent() = runTest {
        watch()
        change(music)
        change(blank.copy(sha256 = "2"))
        advanceTimeBy(800)
        change(blank.copy(sha256 = "2", accountName = "me"))
        change(named("新音乐").copy(sha256 = "2"))
        assertEquals(listOf(emptyList(), listOf("音乐"), listOf("音乐"), listOf("音乐"), listOf("新音乐")), seen)
        advanceTimeBy(60_000)
        assertEquals("nothing is left waiting", listOf("新音乐"), seen.last())
    }

    @Test
    fun aModThatDoesNotStartIsNotWaitedForForever() = runTest {
        watch()
        change(music)
        change(blank)
        advanceTimeBy(24_900)
        assertEquals(listOf("音乐"), seen.last())
        advanceTimeBy(200)
        assertEquals(listOf(null), seen.last())
        change(blank.copy(accountName = "me"))
        assertEquals("it does not come back by itself", listOf(null), seen.last())
    }

    @Test
    fun onlyARunningModWithContentBeforeIsWaitedFor() = runTest {
        watch()
        change(blank)
        assertEquals("a new mod has nothing to show yet", listOf(null), seen.last())
        change(music)
        change(blank.copy(enabled = false))
        assertEquals("the user turned it off", listOf(null), seen.last())
        change(music)
        change()
        change(blank)
        assertEquals("installed again after it was removed", listOf(null), seen.last())
        change(music)
        change(blank.copy(sha256 = "2", enabled = false))
        change(blank.copy(sha256 = "2"))
        assertEquals("updated while it was off", listOf(null), seen.last())
    }

    /** 标签里的内容跟着版本重新取，新脚本还没登记好就去取会落空 */
    @Test
    fun theOldContentKeepsItsOwnVersion() = runTest {
        val versions = mutableListOf<List<String>>()
        backgroundScope.launch { installed.withoutGaps(testTimeSource).collect { mods -> versions += mods.map(InstalledMod::sha256) } }
        runCurrent()
        change(music)
        change(blank.copy(sha256 = "2"))
        change(music.copy(sha256 = "2"))
        assertEquals(listOf(emptyList(), listOf("1"), listOf("1"), listOf("2")), versions)
    }

    @Test
    fun otherModsKeepChangingMeanwhile() = runTest {
        val other = blank.copy(manifest = blank.manifest.copy(id = "com.example.other"))
        val news = other.copy(contributions = ModContributions(source = ModSourceSpec("电台", methods = listOf("search"))))
        watch()
        change(music, other)
        change(blank, news)
        assertEquals(listOf("音乐", "电台"), seen.last())
        advanceTimeBy(24_000)
        change(blank, news.copy(settingsRevision = 1))
        assertEquals(listOf("音乐", "电台"), seen.last())
        advanceTimeBy(1_100)
        assertEquals("another mod does not prolong the wait", listOf(null, "电台"), seen.last())
    }

    @Test
    fun everyModHasItsOwnTimeToStart() = runTest {
        val other = music.copy(manifest = blank.manifest.copy(id = "com.example.other"))
        watch()
        change(music, other)
        change(blank, other)
        advanceTimeBy(3_000)
        change(blank, other.copy(contributions = ModContributions()))
        advanceTimeBy(22_100)
        assertEquals(listOf(null, "音乐"), seen.last())
        advanceTimeBy(3_000)
        assertEquals(listOf(null, null), seen.last())
    }
}
