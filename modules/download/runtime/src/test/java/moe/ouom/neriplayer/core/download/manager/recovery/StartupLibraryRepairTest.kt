package moe.ouom.neriplayer.core.download.manager.recovery

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.local.database.entity.ManagedDownloadArtifactEntity
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 占住歌曲的处理锁：恢复流程能跑完，就说明它没有再去细查这首歌 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class StartupLibraryRepairTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val manager get() = harness.manager
    private lateinit var context: Context
    private val recovery by lazy {
        val audio = buildAudioDownloadCollaborators()
        GlobalDownloadManagerRuntimeWiring(
            audio, DownloadRuntimeDependencies(audio, DownloadOptimisticCatalogEntry(manager.downloadedSongCatalog))
        ).downloadArtifactRecovery
    }

    @Before
    fun setUp() {
        harness.setUp()
        context = onWifi(harness.context)
        ManagedDownloadStorage.invalidateSnapshotForTest()
    }

    @After
    fun tearDown() {
        ManagedDownloadStorage.invalidateSnapshotForTest()
        harness.tearDown()
    }

    @Test
    fun `a finished song is not checked again when the network returns`() = runBlocking {
        storeSong()
        recordArtifact(ManagedDownloadArtifactState.FINALIZED)

        assertNotNull(whileSongIsLocked { recovery.recoverUnfinalizedPublishedAudioFromRoot(context) })
    }

    @Test
    fun `a song without a finished record is still checked one by one`() = runBlocking {
        storeSong()

        assertNull(whileSongIsLocked { recovery.recoverUnfinalizedPublishedAudioFromRoot(context) })
    }

    @Test
    fun `cover repair skips a song whose cover is still in the folder`() = runBlocking {
        storeSong(withCover = true)

        assertNotNull(whileSongIsLocked { repairCovers() })
    }

    @Test
    fun `cover repair still handles a song whose cover file is gone`() = runBlocking {
        storeSong(withCover = false)

        assertNull(whileSongIsLocked { repairCovers() })
    }

    @Test
    fun `cover repair notices a cover that was deleted since the last scan`() = runBlocking {
        storeSong(withCover = true)
        ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        assertTrue(coverFile().delete())

        assertNull(whileSongIsLocked { repairCovers() })
    }

    @Test
    fun `cover repair leaves the shared index alone`() = runBlocking {
        storeSong(withCover = false)
        val scanned = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        coverFile().apply { parentFile?.mkdirs() }.writeBytes(ByteArray(8))

        assertNotNull(whileSongIsLocked { repairCovers() })
        assertSame(scanned, ManagedDownloadStorage.snapshotCacheStoreForTest().peekSnapshot())
    }

    @Test
    fun `cover repair makes way for a folder change`() = runBlocking {
        val songIds = 1L..METADATA_POST_PROCESSING_PARALLELISM + 1L
        songIds.forEach { id -> storeSong(withCover = false, id = id, audioName = "$id.mp3") }
        val lined = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
            .audioEntries.map { audio -> "${audio.nameWithoutExtension}|netease|" }
        val busy = lined.associateWith { stableKey -> holdSong(stableKey) }
        ManagedDownloadStorage.invalidateSnapshotForTest()

        recovery.repairFinalizedDownloadedCoversFromRoot(context)
        // 修封面的一方先占住目录再读索引，读到了就说明已经占住
        awaitUntil { ManagedDownloadStorage.snapshotCacheStoreForTest().peekSnapshot() != null }
        val change = async(Dispatchers.Default) { ManagedDownloadDirectoryMutationFence.closeAndDrain() }
        awaitUntil { ManagedDownloadDirectoryMutationFence.isChangeRequested() }
        lined.dropLast(1).forEach { stableKey -> busy.getValue(stableKey).cancelAndJoin() }

        // 排在最后的那首歌一直占着，还去修它就等不到头
        withTimeout(REPAIR_LIMIT_MS) { change.await() }.close()
        busy.getValue(lined.last()).cancelAndJoin()
    }

    @Test
    fun `settled songs need finished metadata and a finished record`() = runBlocking {
        val finished = DownloadedAudioMetadata(
            stableKey = STABLE_KEY, downloadFinalized = true, metadataEmbeddingState = EMBEDDED, operationId = "op-1"
        )
        assertFalse(SettledPublications.read(context).contains(STABLE_KEY, finished))

        recordArtifact(ManagedDownloadArtifactState.FINALIZED)
        val settled = SettledPublications.read(context)
        assertTrue(settled.contains(STABLE_KEY, finished))
        assertFalse(settled.contains(STABLE_KEY, finished.copy(downloadFinalized = false)))
        assertFalse(settled.contains("other", finished))
    }

    @Test
    fun `a song with an open operation is not settled`() = runBlocking {
        val finished = DownloadedAudioMetadata(
            stableKey = STABLE_KEY, downloadFinalized = true, metadataEmbeddingState = EMBEDDED, operationId = "op-1"
        )
        recordArtifact(ManagedDownloadArtifactState.FINALIZED)

        harness.fixture.upsert(request(testSong(1L), operationId = "op-other"), "CORE_COMMITTED")
        assertTrue(SettledPublications.read(context).contains(STABLE_KEY, finished))
        assertFalse(SettledPublications.read(context).contains(STABLE_KEY, finished.copy(operationId = "op-other")))

        harness.fixture.upsert(request(testSong(SONG_ID), operationId = "op-2"), "RETRYABLE")
        assertFalse(SettledPublications.read(context).contains(STABLE_KEY, finished))
    }

    @Test
    fun `songs whose record is not finished are never settled`() = runBlocking {
        val finished = DownloadedAudioMetadata(
            stableKey = STABLE_KEY, downloadFinalized = true, metadataEmbeddingState = EMBEDDED
        )
        ManagedDownloadArtifactState.entries.filterNot { it == ManagedDownloadArtifactState.FINALIZED }.forEach { state ->
            recordArtifact(state)
            assertFalse(state.name, SettledPublications.read(context).contains(STABLE_KEY, finished))
        }
    }

    private suspend fun <T : Any> whileSongIsLocked(block: suspend () -> T): T? =
        manager.withSongExecutionLock(STABLE_KEY) { withTimeoutOrNull(CHECK_WINDOW_MS) { block() } }

    private suspend fun repairCovers() {
        recovery.repairFinalizedDownloadedCoversFromRoot(context)
        awaitUntil { !manager.startupRecoveryState.finalizedCoverRepair.isActive }
    }

    private suspend fun awaitUntil(condition: () -> Boolean) = withTimeout(REPAIR_LIMIT_MS) {
        while (!condition()) delay(10L)
    }

    /** 占住这首歌的处理锁，直到返回的任务被取消 */
    private suspend fun CoroutineScope.holdSong(stableKey: String): Job {
        val held = CompletableDeferred<Unit>()
        return launch {
            manager.withSongExecutionLock(stableKey) {
                held.complete(Unit)
                awaitCancellation()
            }
        }.also { held.await() }
    }

    private fun libraryRoot(): File = ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context).dir

    private fun coverFile(): File = File(libraryRoot(), "Covers/Song.jpg")

    private fun storeSong(withCover: Boolean = true, id: Long = SONG_ID, audioName: String = AUDIO_NAME) {
        val root = libraryRoot()
        val cover = coverFile()
        if (withCover) {
            cover.parentFile?.mkdirs()
            cover.writeBytes(ByteArray(8))
        }
        File(root, audioName).writeBytes(ByteArray(64))
        File(root, "$audioName$METADATA_SUFFIX").writeText(
            JSONObject()
                .put("stableKey", "$id|netease|")
                .put("songId", id)
                .put("identityAlbum", "netease")
                .put("name", "Song")
                .put("artist", "Artist")
                .put("coverUrl", "http://127.0.0.1:1/cover.jpg")
                .put("coverPath", cover.absolutePath)
                .put("channelId", "netease")
                .put("audioId", id.toString())
                .put("downloadFinalized", true)
                .put("metadataEmbeddingState", EMBEDDED.name)
                .toString()
        )
    }

    private suspend fun recordArtifact(state: ManagedDownloadArtifactState) {
        val rootKey = ManagedDownloadStorage.currentSnapshotRootKey(context)
        harness.fixture.database.managedDownloadArtifactDao().upsertAll(
            listOf(
                ManagedDownloadArtifactEntity(
                    rootKey = rootKey,
                    stableKey = STABLE_KEY,
                    artifactId = "managed:$STABLE_KEY",
                    state = state.name,
                    leaseId = null,
                    audioReference = null,
                    audioName = AUDIO_NAME,
                    fileSize = null,
                    contentHash = null,
                    libraryAddedAtMs = null,
                    sourceCreatedAtMs = null,
                    sourceModifiedAtMs = null,
                    downloadedAtMs = null,
                    migratedAtMs = null,
                    finalizedAtMs = null,
                    updatedAtMs = 1L,
                    needsReconcile = false,
                    lastErrorCode = null
                )
            )
        )
    }

    private fun onWifi(base: Context): Context {
        val connectivity = mock(ConnectivityManager::class.java)
        val network = mock(Network::class.java)
        val capabilities = mock(NetworkCapabilities::class.java)
        `when`(connectivity.activeNetwork).thenReturn(network)
        `when`(connectivity.getNetworkCapabilities(network)).thenReturn(capabilities)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(true)
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? =
                if (name == Context.CONNECTIVITY_SERVICE) connectivity else super.getSystemService(name)
        }
    }

    private companion object {
        const val SONG_ID = 637L
        const val STABLE_KEY = "637|netease|"
        const val AUDIO_NAME = "Artist - Song.mp3"
        const val CHECK_WINDOW_MS = 3_000L
        const val REPAIR_LIMIT_MS = 60_000L
        val EMBEDDED = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED
    }
}
