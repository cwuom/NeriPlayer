package moe.ouom.neriplayer.core.download.manager.catalog.metadata

import java.io.File
import kotlinx.coroutines.runBlocking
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

/** 只有连续两遍都扫到空目录，才能清空下载列表，中间有一遍没读成就得重新算 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EmptyFolderConfirmationTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = FolderScanTestHarness(directory)
    private val folder: File by lazy { harness.defaultFolder }
    private val aside: File by lazy { File(directory.root, "aside") }

    @Before
    fun setUp() = harness.setUp()

    @After
    fun tearDown() = harness.tearDown()

    @Test
    fun `an unreadable folder between two empty scans keeps the list`() = runBlocking {
        listSong(folder)
        showEmptyFolder()
        harness.onceListed(::showUnreadableFolder)
        assertNotPublished(harness.scan())
        assertEquals(listOf("song"), harness.songNames)

        showEmptyFolder()
        // 恢复后的第一遍还是空的，紧接着的补扫时歌曲已经回来
        harness.onceListed(::showSongs)

        assertPublished(harness.scan())
        assertEquals(listOf("song"), harness.songNames)
    }

    @Test
    fun `a listing remembered from before a failure is not a second empty scan`() = runBlocking {
        listSong(folder)
        showEmptyFolder()
        harness.onceListed(::showUnreadableFolder)
        assertNotPublished(harness.scan())
        showEmptyFolder()
        // 普通扫描不重新列目录，拿到的可能还是出错之前那份空结果
        assertNotPublished(harness.scan(forceRefresh = false))
        harness.onceListed(::showSongs)

        assertPublished(harness.scan())
        assertEquals(listOf("song"), harness.songNames)
    }

    @Test
    fun `a card that denies access between two empty scans keeps the list`() = runBlocking {
        val card = harness.card
        harness.useCard()
        listSong(card.file(""))
        val files = harness.songFiles(card.file(""), "song").associateWith(File::readBytes)
        files.keys.forEach { file -> assertTrue(file.delete()) }
        // SD 卡自己还要多确认一遍，第二遍空结果才会算数
        harness.onceListed { harness.onceListed { card.queriesDenied = true } }
        assertNotPublished(harness.scan())
        assertEquals(listOf("song"), harness.songNames)

        card.queriesDenied = false
        harness.onceListed { files.forEach { (file, content) -> file.writeBytes(content) } }

        assertPublished(harness.scan())
        assertEquals(listOf("song"), harness.songNames)
    }

    @Test
    fun `two empty scans in a row clear the list`() = runBlocking {
        listSong(folder)
        showEmptyFolder()

        assertPublished(harness.scan())

        assertEquals(emptyList<String>(), harness.songNames)
    }

    @Test
    fun `a folder that stays empty after a failed scan is still cleared`() = runBlocking {
        listSong(folder)
        showEmptyFolder()
        harness.onceListed(::showUnreadableFolder)
        assertNotPublished(harness.scan())
        showEmptyFolder()

        assertPublished(harness.scan())

        assertEquals(emptyList<String>(), harness.songNames)
    }

    private suspend fun listSong(place: File) {
        harness.storeSong(place, "song")
        assertPublished(harness.scan())
        assertEquals(listOf("song"), harness.songNames)
    }

    private fun showEmptyFolder() = replaceFolder { folder.isDirectory || folder.mkdirs() }

    /** 同名的普通文件列不出内容，和暂时读不到的目录表现一样 */
    private fun showUnreadableFolder() = replaceFolder(folder::createNewFile)

    private fun showSongs() = replaceFolder { aside.renameTo(folder) }

    /** Windows 上刚发布的歌还有人在读时目录挪不动，扫描也会顺手把目录建回来，所以要多试几次 */
    private fun replaceFolder(create: () -> Boolean) {
        val giveUpAtNs = System.nanoTime() + REPLACE_LIMIT_NS
        while (!((if (aside.exists()) folder.deleteRecursively() else folder.renameTo(aside)) && create())) {
            assertTrue("换不掉 $folder", System.nanoTime() < giveUpAtNs)
            Thread.sleep(20L)
        }
    }

    private fun assertPublished(outcome: ManagedLibraryRefreshOutcome) =
        assertTrue(outcome.toString(), outcome is ManagedLibraryRefreshOutcome.Published)

    private fun assertNotPublished(outcome: ManagedLibraryRefreshOutcome) =
        assertTrue(outcome.toString(), outcome !is ManagedLibraryRefreshOutcome.Published)

    private companion object {
        const val REPLACE_LIMIT_NS = 5_000_000_000L
    }
}
