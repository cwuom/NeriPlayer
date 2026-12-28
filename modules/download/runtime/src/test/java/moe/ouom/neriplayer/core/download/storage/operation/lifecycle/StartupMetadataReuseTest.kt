package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import android.content.Context
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.DownloadedSongMetadataSyncOutcome
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.SnapshotEntryBucket.LYRIC
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationCoordinator
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationResult
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutator
import moe.ouom.neriplayer.core.download.index.ManagedLibraryIndexEntry
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogMetadata
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.storage.COVER_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.MANAGED_LIBRARY_INDEX_DIR_NAME
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import moe.ouom.neriplayer.core.download.storage.entry.ManagedDownloadStoredEntryMapper
import moe.ouom.neriplayer.core.download.storage.facade.unchangedFinalizedMetadata
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageFastIndex
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotRoomStore
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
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

    private var previousJobs = emptySet<Job>()

    @Before
    fun setUp() {
        previousJobs = ManagedDownloadStorage.snapshotJobsForTest()
        harness.setUp()
        ManagedDownloadStorage.invalidateSnapshotForTest()
    }

    @After
    fun tearDown() {
        try {
            ManagedDownloadStorage.invalidateSnapshotForTest()
            runBlocking {
                (ManagedDownloadStorage.snapshotJobsForTest() - previousJobs).forEach { it.cancelAndJoin() }
            }
        } finally {
            harness.tearDown()
        }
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
        val scanned = scan()
        val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()
        cache.invalidate(context)
        assertNull(cache.readSavedSnapshot(context, rootKey()))
        cache.putSnapshot(context, rootKey(), preview(scanned))
        rewriteUnnoticed("a", artist = "New A")

        assertEquals("New A", scan().artistOf("a"))
    }

    @Test
    fun `a song written during this run wins over the saved index`() = runBlocking {
        storeSong("a", artist = "Old A")
        val saved = scan()
        saveIndex(saved)
        val written = saved.metadataByAudioName.mapValues { (_, metadata) -> metadata.copy(artist = "Now A") }
        ManagedDownloadStorage.snapshotCacheStoreForTest().putSnapshot(
            context, rootKey(), preview(saved, saved.metadataEntriesByAudioName.values.toList(), written)
        )

        assertEquals("Now A", scan().artistOf("a"))
    }

    @Test
    fun `files of unknown size are always read again`() {
        val metadata = DownloadedAudioMetadata(stableKey = "a|netease|")
        val known = StoredEntry("a.json", "content://a", "content://a", null, 42L, SAVED_AT_MS)

        assertTrue(canReuseCachedDownloadedMetadata(known, known, metadata))
        listOf(known.copy(sizeBytes = 0L, sizeKnown = false), known.copy(sizeBytes = 0L), known.copy(sizeBytes = -1L))
            .forEach { unknown -> assertFalse(canReuseCachedDownloadedMetadata(unknown, unknown, metadata)) }
    }

    @Test
    fun `a scan overtaken by another update runs again instead of leaving the preview`() = runBlocking {
        storeSong("a", artist = "Old A")
        restartWithPreview()
        storeSong("new", artist = "New B")
        val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()
        val lyric = StoredEntry("a.lrc", "/lyrics/a.lrc", "/lyrics/a.lrc", null, 1L, 1L)

        val snapshot = scanWhile(updates = 2) { cache.updateAfterStoredEntryWrite(context, lyric, LYRIC) }

        assertTrue(snapshot.rootEntriesComplete)
        assertEquals(setOf("a.mp3", "new.mp3"), snapshot.metadataByAudioName.keys)
        assertEquals(snapshot, cache.peekSnapshot())
    }

    @Test
    fun `an ordinary lookup that is overtaken lists the folder again`() = runBlocking {
        storeSong("a", artist = "Old A")
        val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()
        val lyric = StoredEntry("a.lrc", "/lyrics/a.lrc", "/lyrics/a.lrc", null, 1L, 1L)

        val snapshot = scanWhile(updates = 1, forceRefresh = false) {
            cache.updateAfterStoredEntryWrite(context, lyric, LYRIC)
        }

        assertTrue(snapshot.rootEntriesComplete)
        assertEquals(setOf("a.mp3"), snapshot.metadataByAudioName.keys)
    }

    @Test
    fun `a scan overtaken again and again gives up`() = runBlocking {
        storeSong("a", artist = "Old A")
        restartWithPreview()
        val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()
        val lyric = StoredEntry("a.lrc", "/lyrics/a.lrc", "/lyrics/a.lrc", null, 1L, 1L)
        var updates = 0

        val snapshot = scanWhile(updates = Int.MAX_VALUE) {
            updates++
            cache.updateAfterStoredEntryWrite(context, lyric, LYRIC)
        }

        assertFalse(snapshot.rootEntriesComplete)
        assertEquals(3, updates)
    }

    @Test
    fun `what was scanned before a deletion is not used after it`() = runBlocking {
        storeSong("a", artist = "Old A")
        restartWithPreview()
        val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()

        val snapshot = scanWhile(updates = 1) { cache.updateAfterDelete(context, setOf("/other/b.mp3")) }
        rewriteUnnoticed("a", artist = "New A")

        assertFalse(snapshot.rootEntriesComplete)
        assertEquals("New A", scan().artistOf("a"))
    }

    @Test
    fun `a preview read before the library was reset is not shown after it`() = runBlocking {
        writeFastIndex("a")
        val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()

        assertTrue(restorePreviewWhile {})
        assertEquals("a.mp3", cache.peekSnapshot()?.audioEntries?.single()?.name)
        assertFalse(restorePreviewWhile { cache.invalidate(context) })

        assertNull(cache.peekSnapshot())
    }

    @Test
    fun `a late preview does not replace a finished scan`() = runBlocking {
        writeFastIndex("a")
        val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()
        val scanned = scan()
        cache.invalidate(context)

        assertTrue(restorePreviewWhile { cache.putSnapshot(context, runBlocking { rootKey() }, scanned) })
        assertEquals(scanned, cache.peekSnapshot())

        assertTrue(restorePreviewWhile {})
        assertEquals(scanned, cache.peekSnapshot())
    }

    @Test
    fun `songs missing from a listing that was cut short still match the saved index`() = runBlocking {
        storeSong("a", artist = "Old A")
        storeSong("b", artist = "Old B")
        val saved = scan()
        saveIndex(saved)
        val onlyA = saved.metadataByAudioName.filterKeys { it == "a.mp3" }
        ManagedDownloadStorage.snapshotCacheStoreForTest().putSnapshot(
            context, rootKey(), preview(saved, listOf(saved.metadataEntriesByAudioName.getValue("a.mp3")), onlyA)
        )
        rewriteUnnoticed("b", artist = "New B")

        assertEquals("Old B", scan().artistOf("b"))
    }

    @Test
    fun `partly reused metadata keeps the order of the folder`() = runBlocking {
        val names = listOf("a", "b", "c", "d")
        names.forEach { name -> storeSong(name, artist = "Old") }
        val folderOrder = scan().metadataByAudioName.keys.toList()
        restartWithPreview()
        storeSong("a", artist = "New", modifiedAtMs = LATER_MS)
        storeSong("c", artist = "New", modifiedAtMs = LATER_MS)

        val snapshot = scan()

        assertEquals(folderOrder, snapshot.metadataByAudioName.keys.toList())
        assertEquals(listOf("New", "Old", "New", "Old"), names.map { name -> snapshot.artistOf(name) })
    }

    @Test
    fun `the saved index holds what the files say`() = runBlocking {
        val early = JSONObject()
            .put("name", "early")
            .put("originalCoverUrl", "https://example.com/early.jpg")
            .put("matchedLyric", "[00:01.00]line")
            .put("downloadTimeMs", SAVED_AT_MS)
        songFiles("early").let { (audio, metadata) ->
            audio.writeBytes(ByteArray(64))
            metadata.writeText(early.toString())
        }
        storeSong("open", artist = "Old", finalized = false)
        storeSong("done", artist = "Old")
        val scanned = scan()
        val store = ManagedDownloadSnapshotRoomStore(context)

        saveIndex(scanned)

        assertNull(scanned.metadataByAudioName.getValue("early.mp3").coverPath)
        val restored = checkNotNull(store.restore(rootKey())).second
        assertEquals(scanned.metadataByAudioName, restored.metadataByAudioName)
        assertEquals(scanned.metadataEntriesByAudioName, restored.metadataEntriesByAudioName)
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

    @Test
    fun `startup cleanup reads unfinished songs again and skips unchanged finished ones`() = runBlocking {
        storeSong("done", artist = "Old A")
        storeSong("redone", artist = "Old B")
        storeSong("open", artist = "Old C", finalized = false)
        val saved = scan()
        storeSong("redone", artist = "New B", modifiedAtMs = LATER_MS)

        val unchanged = unchangedFinalizedMetadata(entriesInRoot(), saved)

        assertEquals(listOf("Old A"), unchanged.map { it.metadata.artist })
        assertTrue(unchangedFinalizedMetadata(entriesInRoot(), saved = null).isEmpty())
    }

    @Test
    fun `startup cleanup still removes a song that never arrived`() = runBlocking {
        storeSong("done", artist = "Old A")
        restartWithPreview()
        val lost = songFiles("lost").also { storeSong("lost", artist = "Old B", finalized = false) }
        assertTrue(lost.first().delete())

        val result = ManagedDownloadStorage.reconcilePendingArtifactsAfterStorageMutation(context)

        assertEquals(1, result.cleanedCount)
        assertFalse(lost.last().exists())
        songFiles("done").forEach { file -> assertTrue(file.exists()) }
    }

    @Test
    fun `startup cleanup keeps a cover the saved index does not know to be in use`() = runBlocking {
        val (old, used, unused) = listOf("old.jpg", "new.jpg", "own.jpg").map(::storeCover)
        storeSong("done", artist = "Old A", cover = old)
        restartWithPreview()
        rewriteUnnoticed("done", artist = "Old A", cover = used)
        listOf("lost" to used, "gone" to unused).forEach { (name, cover) ->
            storeSong(name, artist = "Old B", finalized = false, cover = cover)
            assertTrue(songFiles(name).first().delete())
        }

        val result = ManagedDownloadStorage.reconcilePendingArtifactsAfterStorageMutation(context)

        assertEquals(3, result.cleanedCount)
        assertTrue(used.exists())
        assertFalse(unused.exists())
    }

    @Test
    fun `startup cleanup keeps every cover while the file of a song cannot be read`() = runBlocking {
        val cover = storeCover("new.jpg")
        storeSong("done", artist = "Old A")
        restartWithPreview()
        val metadata = songFiles("done").last()
        metadata.writeBytes(ByteArray(metadata.length().toInt()))
        assertTrue(metadata.setLastModified(SAVED_AT_MS))
        storeSong("lost", artist = "Old B", finalized = false, cover = cover)
        val (audio, unfinished) = songFiles("lost")
        assertTrue(audio.delete())

        val result = ManagedDownloadStorage.reconcilePendingArtifactsAfterStorageMutation(context)

        assertEquals(1, result.cleanedCount)
        assertFalse(unfinished.exists())
        assertTrue(cover.exists())
    }

    @Test
    fun `completion and later edits keep the saved preview current even after an entry is lost`() = runBlocking {
        val manager = harness.manager
        val catalog = DownloadedSongCatalogState()
        val optimistic = DownloadOptimisticCatalogEntry(catalog)
        val publication = mock(DownloadCatalogPublication::class.java)
        val audio = songFiles("track").first().apply { writeBytes(ByteArray(64)) }.toStoredEntry()
        val song = testSong(146L, "First").copy(
            channelId = "netease", audioId = "146", localFilePath = audio.reference
        )
        assertTrue(manager.downloadedAudioMetadataStore.persist(
            context, audio, song, metadataEmbeddingState = DownloadedAudioEmbeddingState.USER_DISABLED,
            resolveExistingSidecars = false
        ))
        fun savedEntry() = requireNotNull(ManagedDownloadStorage.fastIndexForTest()
            .readFastIndexWithRootEntriesBlocking(context)).entries.singleOrNull { it.stableKey == song.stableKey() }

        val runtime = coroutineScope {
            DownloadRuntime(this, manager.executionState, manager.downloadCancellation, catalog, publication,
                { AudioDownloadManager.operationRegistry }, manager.assetEnrichmentCoordinator, optimistic
            ).also { it.publishCompletedDownloadOptimistically(context, song, audio) }
        }
        assertEquals("First", savedEntry()?.title)
        val edits = DownloadCatalogMetadata(this, publication, runtime, manager.downloadedAudioMetadataStore,
            manager.downloadedSongBuilder, catalog, optimistic)
        for (title in listOf("Edited", "Restored")) {
            if (title == "Restored") {
                ManagedDownloadStorage.removeFastIndexEntries(context, setOf(song.stableKey()))
                assertNull(savedEntry())
            }
            assertEquals(DownloadedSongMetadataSyncOutcome.SUCCESS,
                edits.syncDownloadedSongMetadataNowImpl(song.copy(name = title)))
            val saved = requireNotNull(savedEntry())
            assertEquals(title, saved.title)
            assertEquals(audio.reference, saved.audioReference)
            assertEquals(audio.name + METADATA_SUFFIX, saved.metadataName)
        }
    }

    private suspend fun writeFastIndex(name: String) {
        storeSong(name, artist = "Old A")
        ManagedDownloadStorage.manifestForTest().ensureManagedLibraryManifest(context)
        val written = ManagedDownloadStorage.fastIndexForTest().upsertCompleteFastIndexEntry(
            context,
            ManagedLibraryIndexEntry(
                stableKey = "$name|netease|",
                artifactId = name,
                audioName = "$name.mp3",
                audioReference = songFiles(name).first().absolutePath,
                metadataName = null,
                state = "FINALIZED",
                downloadTimeMs = null,
                updatedAtMs = SAVED_AT_MS
            )
        )
        assertTrue(written.toString(), written is ManagedLibraryFastIndexMutationResult.Updated)
    }

    /** 先停掉应用自己排队的保存，免得两边同时写一个文件 */
    private suspend fun saveIndex(saved: DownloadLibrarySnapshot) {
        (ManagedDownloadStorage.snapshotJobsForTest() - previousJobs).forEach { job -> job.cancelAndJoin() }
        assertTrue(ManagedDownloadSnapshotRoomStore(context).persist(rootKey(), saved))
    }

    /** 上次运行存下了完整索引，这次启动内存里只有预览 */
    private suspend fun restartWithPreview() {
        val saved = scan()
        saveIndex(saved)
        ManagedDownloadStorage.snapshotCacheStoreForTest().putSnapshot(context, rootKey(), preview(saved))
    }

    private fun preview(
        saved: DownloadLibrarySnapshot,
        metadataEntries: List<StoredEntry> = emptyList(),
        metadata: Map<String, DownloadedAudioMetadata> = saved.metadataByAudioName
    ): DownloadLibrarySnapshot = ManagedDownloadSnapshotIndex.compose(
        audioEntries = saved.audioEntries,
        metadataEntries = metadataEntries,
        metadataByAudioName = metadata,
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

    /** 每次刚列完目录就先执行 [update]，前 [updates] 次扫描都会被它抢先 */
    private fun scanWhile(
        updates: Int,
        forceRefresh: Boolean = true,
        update: () -> Unit
    ): DownloadLibrarySnapshot {
        val root = ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context)
        val directories = spy(ManagedDownloadStorage.treeDirectoriesForTest())
        var left = updates
        doAnswer { listing -> listing.callRealMethod().also { if (left-- > 0) update() } }
            .`when`(directories).refreshDownloadLibraryEntries(context, root)
        return ManagedDownloadStorageSnapshotBuilder(
            snapshotBuildLock = Any(),
            snapshotCacheStore = ManagedDownloadStorage.snapshotCacheStoreForTest(),
            treeDirectories = directories,
            directoryAccess = ManagedDownloadStorage.directoryAccessForTest(),
            metadata = ManagedDownloadStorage.metadataForTest(),
            temporaryRoot = ManagedDownloadStorageTemporaryRoot(
                ManagedDownloadStorage.treeChildRegistryForTest(), directories
            ),
            snapshotIndex = ManagedDownloadSnapshotIndex
        ).buildDownloadLibrarySnapshotBlocking(context, forceRefresh)
    }

    /** 列出索引分片时执行 [update] */
    private fun restorePreviewWhile(update: () -> Unit): Boolean {
        val root = ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context)
        val directories = spy(ManagedDownloadStorage.treeDirectoriesForTest())
        doAnswer { listing -> listing.callRealMethod().also { update() } }
            .`when`(directories).listSubdirectoryEntries(context, root, MANAGED_LIBRARY_INDEX_DIR_NAME)
        return ManagedDownloadStorageFastIndex(
            commitWriter = mock(ManagedDownloadStorageCommitWriter::class.java),
            fastIndexMutationCoordinator = mock(ManagedLibraryFastIndexMutationCoordinator::class.java),
            fastIndexMutator = mock(ManagedLibraryFastIndexMutator::class.java),
            snapshotCacheStore = ManagedDownloadStorage.snapshotCacheStoreForTest(),
            treeDirectories = directories,
            directoryAccess = ManagedDownloadStorage.directoryAccessForTest(),
            manifest = ManagedDownloadStorage.manifestForTest(),
            snapshotIndex = ManagedDownloadSnapshotIndex
        ).restoreFastIndexPreviewBlocking(context)
    }

    private suspend fun rootKey(): String = ManagedDownloadStorage.currentSnapshotRootKey(context)

    private fun DownloadLibrarySnapshot.artistOf(name: String): String? = metadataByAudioName["$name.mp3"]?.artist

    private fun songFiles(name: String): List<File> {
        val root = ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context).dir
        return listOf(File(root, "$name.mp3"), File(root, "$name.mp3$METADATA_SUFFIX"))
    }

    private fun storeCover(name: String): File {
        val covers = File(songFiles(name).first().parentFile, COVER_SUBDIRECTORY).apply { mkdirs() }
        return File(covers, name).apply { writeBytes(ByteArray(16)) }
    }

    private fun entriesInRoot() = songFiles("done").first().parentFile?.listFiles().orEmpty()
        .map(ManagedDownloadStoredEntryMapper::fromFile)

    private fun storeSong(
        name: String,
        artist: String,
        modifiedAtMs: Long = SAVED_AT_MS,
        finalized: Boolean = true,
        cover: File? = null
    ) {
        val (audio, metadata) = songFiles(name)
        audio.writeBytes(ByteArray(64))
        metadata.writeText(
            JSONObject()
                .put("stableKey", "$name|netease|")
                .put("name", name)
                .put("artist", artist)
                .put("downloadFinalized", finalized)
                .put("coverPath", cover?.absolutePath)
                .toString()
        )
        assertTrue(metadata.setLastModified(modifiedAtMs))
    }

    /** 内容变了但大小和时间都不变：读到旧内容就说明没有重新打开文件 */
    private fun rewriteUnnoticed(name: String, artist: String, cover: File? = null) {
        val metadata = songFiles(name).last()
        val (size, modifiedAtMs) = metadata.length() to metadata.lastModified()
        storeSong(name, artist, modifiedAtMs, cover = cover)
        assertEquals(size, metadata.length())
    }

    private companion object {
        const val SAVED_AT_MS = 1_700_000_000_000L
        const val LATER_MS = SAVED_AT_MS + 60_000L
    }
}
