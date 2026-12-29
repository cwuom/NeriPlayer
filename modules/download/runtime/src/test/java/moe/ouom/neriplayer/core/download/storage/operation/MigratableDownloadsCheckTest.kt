package moe.ouom.neriplayer.core.download.storage.operation

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 换目录前先看旧目录里有没有要搬的歌，用户正等着这个回答 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MigratableDownloadsCheckTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = FolderScanTestHarness(directory)
    private val card get() = harness.card
    private val listings = AtomicInteger()

    @Before
    fun setUp() {
        harness.setUp()
        card.afterListing = { listings.incrementAndGet() }
        listOf(COVER_SUBDIRECTORY, LYRIC_SUBDIRECTORY).forEach { card.file(it).mkdirs() }
    }

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `a card with downloads answers after a single listing`() = runBlocking {
        repeat(20) { harness.storeSong(card.file(""), "song $it") }

        assertTrue(hasDownloadsToMove())

        // SD 卡列一次目录就很慢，歌再多也不能逐个打开或者把子目录都翻一遍
        assertEquals(1, listings.get())
    }

    @Test
    fun `a card that only holds other music has nothing to move`() = runBlocking {
        card.file("recording.mp3").writeBytes(ByteArray(64))

        assertFalse(hasDownloadsToMove())
    }

    private suspend fun hasDownloadsToMove() =
        ManagedDownloadStorage.hasMigratableDownloads(harness.context, card.tree.toString())
}
