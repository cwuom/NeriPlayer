package moe.ouom.neriplayer.core.download.manager.catalog.metadata

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 旧目录还在扫描时换了下载目录，等结果的一方必须拿到新目录的结果 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class FolderSwitchDuringScanTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = FolderScanTestHarness(directory)

    private lateinit var afterSwitch: Deferred<ManagedLibraryRefreshOutcome>

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `songs of the old folder are not shown for the new one`() = runBlocking {
        harness.storeSong(harness.defaultFolder, "old")
        harness.storeSong(harness.card.file(""), "new")
        harness.onceListed(::switchToCard)

        harness.scan()

        assertCardIsShown("new")
    }

    @Test
    fun `a switch right after the old folder was published still lists the new one`() = runBlocking {
        harness.storeSong(harness.defaultFolder, "old")
        harness.storeSong(harness.card.file(""), "new")
        harness.beforeNextScanEnds(::switchToCard)

        harness.scan()

        assertCardIsShown("new")
    }

    @Test
    fun `a switch while the old result is being recorded shows nothing of the old folder`() {
        harness.storeSong(harness.defaultFolder, "old")
        harness.storeSong(harness.card.file(""), "new")
        var shownBeforeCard: List<String>? = null

        // 占住列表的锁：旧目录的结果已经写进下载记录，正等着发布
        synchronized(harness.catalog.mutationLock) {
            harness.requestScan()
            runBlocking {
                withTimeout(WAIT_LIMIT_MS) {
                    while (harness.recordedArtifacts(harness.rootKey()).isEmpty()) delay(10L)
                }
            }
            harness.onceListed { shownBeforeCard = harness.songNames }
            switchToCard()
        }

        runBlocking { assertCardIsShown("new") }
        assertEquals(emptyList<String>(), shownBeforeCard)
    }

    @Test
    fun `switching between two empty folders moves the list to the new one`() = runBlocking {
        assertPublished(harness.scan())
        harness.useCard()

        assertPublished(harness.scan())

        assertEquals(harness.rootKey(), harness.catalog.rootKey)
    }

    @Test
    fun `an empty old folder does not wipe the records of the new one`() = runBlocking {
        harness.storeSong(harness.defaultFolder, "old")
        assertPublished(harness.scan())
        harness.useCard()
        val cardKey = harness.rootKey()
        harness.recordArtifact(cardKey, "unfinished|netease|")
        harness.useDefaultFolder()
        harness.storeSong(harness.card.file(""), "new")
        harness.songFiles(harness.defaultFolder, "old").forEach { file -> assertTrue(file.delete()) }
        harness.onceListed(::switchToCard)

        harness.scan()

        assertCardIsShown("new")
        assertEquals(setOf("new|netease|", "unfinished|netease|"), harness.recordedArtifacts(cardKey))
    }

    @Test
    fun `a failure of the old folder is not reported for the new one`() = runBlocking {
        harness.storeSong(harness.card.file(""), "new")
        harness.defaultFolder.let { folder ->
            assertTrue(folder.delete())
            assertTrue(folder.createNewFile())
        }
        harness.onceListed(::switchToCard)

        harness.scan()

        assertCardIsShown("new")
    }

    @Test
    fun `an ordinary scan overtaken by a switch lists the new folder too`() = runBlocking {
        harness.storeSong(harness.defaultFolder, "old")
        harness.storeSong(harness.card.file(""), "new")
        harness.onceListed(harness::useCard)

        assertPublished(withTimeout(WAIT_LIMIT_MS) { harness.scan(forceRefresh = false) })

        assertEquals(listOf("new"), harness.songNames)
        assertEquals(harness.rootKey(), harness.catalog.rootKey)
    }

    @Test
    fun `switching back during the scan lists the first folder again`() = runBlocking {
        harness.storeSong(harness.defaultFolder, "old")
        harness.storeSong(harness.card.file(""), "new")
        harness.onceListed {
            harness.useCard()
            harness.onceListed(harness::useDefaultFolder)
        }

        assertPublished(withTimeout(WAIT_LIMIT_MS) { harness.scan() })

        assertEquals(listOf("old"), harness.songNames)
        assertEquals(harness.rootKey(), harness.catalog.rootKey)
    }

    private fun switchToCard() {
        harness.useCard()
        afterSwitch = harness.requestScan()
    }

    private suspend fun assertCardIsShown(song: String) {
        val outcome = assertPublished(withTimeout(WAIT_LIMIT_MS) { afterSwitch.await() })
        assertEquals(listOf(song), harness.songNames)
        assertEquals(harness.rootKey(), harness.catalog.rootKey)
        assertEquals(harness.rootKey(), outcome.rootKey)
        assertEquals(setOf("$song.mp3"), outcome.audioFileNames)
    }

    private fun assertPublished(outcome: ManagedLibraryRefreshOutcome): ManagedLibraryRefreshOutcome.Published {
        assertTrue(outcome.toString(), outcome is ManagedLibraryRefreshOutcome.Published)
        return outcome as ManagedLibraryRefreshOutcome.Published
    }

    private companion object {
        const val WAIT_LIMIT_MS = 30_000L
    }
}
