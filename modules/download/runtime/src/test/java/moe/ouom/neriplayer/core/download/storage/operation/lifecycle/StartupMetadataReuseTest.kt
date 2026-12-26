package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import android.content.Context
import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotRoomStore
import org.json.JSONObject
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

/** 冷启动时先出现预览索引，随后的整库扫描应当只重读变过的信息文件 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class StartupMetadataReuseTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val context: Context get() = harness.context

    @Before
    fun setUp() {
        harness.setUp()
        ManagedDownloadStorage.invalidateSnapshotForTest()
    }

    @After
    fun tearDown() {
        ManagedDownloadStorage.invalidateSnapshotForTest()
        harness.tearDown()
    }

    @Test
    fun `unchanged metadata files are not read again after a preview`() = runBlocking {
        storeSong("a", artist = "Old A")
        storeSong("b", artist = "Old B")
        restartWithPreview()
        rewriteUnnoticed("a", artist = "New A")
        storeSong("b", artist = "New B", modifiedAtMs = LATER_MS)

        val snapshot = scan()

        assertEquals("Old A", snapshot.artistOf("a"))
        assertEquals("New B", snapshot.artistOf("b"))
        assertTrue(snapshot.rootEntriesComplete)
    }

    @Test
    fun `a scan that is not published hands its metadata to the next one`() = runBlocking {
        storeSong("a", artist = "Old A")
        restartWithPreview()
        storeSong("a", artist = "Now A", modifiedAtMs = LATER_MS)

        assertEquals("Now A", scan(includeMetadataLess = true).artistOf("a"))
        rewriteUnnoticed("a", artist = "Etc A")

        assertEquals("Now A", scan().artistOf("a"))
    }

    @Test
    fun `without a saved index every metadata file is read`() = runBlocking {
        storeSong("a", artist = "Old A")
        ManagedDownloadStorage.snapshotCacheStoreForTest().putSnapshot(context, rootKey(), preview(scan()))
        ManagedDownloadSnapshotRoomStore(context).clear()
        rewriteUnnoticed("a", artist = "New A")

        assertEquals("New A", scan().artistOf("a"))
    }

    @Test
    fun `songs added or removed while the app was closed are noticed`() = runBlocking {
        storeSong("a", artist = "Old A")
        storeSong("b", artist = "Old B")
        restartWithPreview()
        songFiles("b").forEach { file -> assertTrue(file.delete()) }
        storeSong("c", artist = "New C")

        val snapshot = scan()

        assertEquals(setOf("a.mp3", "c.mp3"), snapshot.audioEntries.mapTo(hashSetOf()) { it.name })
        assertEquals(setOf("a.mp3", "c.mp3"), snapshot.metadataByAudioName.keys)
    }

    /** 上次运行存下了完整索引，这次启动内存里只有预览 */
    private suspend fun restartWithPreview() {
        val saved = scan()
        assertTrue(ManagedDownloadSnapshotRoomStore(context).persist(rootKey(), saved))
        ManagedDownloadStorage.snapshotCacheStoreForTest().putSnapshot(context, rootKey(), preview(saved))
    }

    private fun preview(saved: DownloadLibrarySnapshot): DownloadLibrarySnapshot = ManagedDownloadSnapshotIndex.compose(
        audioEntries = saved.audioEntries,
        metadataEntries = emptyList(),
        metadataByAudioName = saved.metadataByAudioName,
        coverEntries = emptyList(),
        lyricEntries = emptyList(),
        rootEntriesComplete = false,
        sidecarEntriesComplete = false
    )

    private suspend fun scan(includeMetadataLess: Boolean = false): DownloadLibrarySnapshot =
        ManagedDownloadStorage.buildDownloadLibrarySnapshot(
            context = context,
            forceRefresh = true,
            includeMetadataLessAudioForLegacyUpgrade = includeMetadataLess
        )

    private suspend fun rootKey(): String = ManagedDownloadStorage.currentSnapshotRootKey(context)

    private fun DownloadLibrarySnapshot.artistOf(name: String): String? = metadataByAudioName["$name.mp3"]?.artist

    private fun songFiles(name: String): List<File> {
        val root = ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context).dir
        return listOf(File(root, "$name.mp3"), File(root, "$name.mp3$METADATA_SUFFIX"))
    }

    private fun storeSong(name: String, artist: String, modifiedAtMs: Long = SAVED_AT_MS) {
        val (audio, metadata) = songFiles(name)
        audio.writeBytes(ByteArray(64))
        metadata.writeText(
            JSONObject()
                .put("stableKey", "$name|netease|")
                .put("name", name)
                .put("artist", artist)
                .put("downloadFinalized", true)
                .toString()
        )
        assertTrue(metadata.setLastModified(modifiedAtMs))
    }

    /** 内容变了但大小和时间都不变：读到旧内容就说明没有重新打开文件 */
    private fun rewriteUnnoticed(name: String, artist: String) {
        val metadata = songFiles(name).last()
        val (size, modifiedAtMs) = metadata.length() to metadata.lastModified()
        storeSong(name, artist, modifiedAtMs)
        assertEquals(size, metadata.length())
    }

    private companion object {
        const val SAVED_AT_MS = 1_700_000_000_000L
        const val LATER_MS = SAVED_AT_MS + 60_000L
    }
}
