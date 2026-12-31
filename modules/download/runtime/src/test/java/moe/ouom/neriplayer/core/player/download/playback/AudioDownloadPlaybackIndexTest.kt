package moe.ouom.neriplayer.core.player.download.playback

import android.net.Uri
import java.io.File
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.PlaybackCatalogTestSupport
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.emptyDownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotRoomStore
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AudioDownloadPlaybackIndexTest {
    @get:Rule
    val directory = TemporaryFolder()
    private val harness = DownloadClearTestHarness(directory)
    private val context get() = harness.context
    private val cache = ManagedDownloadStorage.snapshotCacheStoreForTest()
    private val previousDirectory = ManagedDownloadStorage.configuredDirectoryUri()
    private val previousJobs = ManagedDownloadStorage.snapshotJobsForTest()
    private val catalog = PlaybackCatalogTestSupport()
    private val coordinator = AudioDownloadPlaybackCoordinator(
        AudioDownloadReferenceRegistry(30_000L, 16),
        isSongDownloadActive = { false },
        directoryMutationWaitMs = 1L,
        explicitLocalFileReference = { false }
    )
    private lateinit var song: SongItem

    @Before
    fun setUp() {
        harness.setUp()
        ManagedDownloadStorage.settingsForTest().updateDirectoryUri(null)
        cache.putSnapshot(context, cache.currentKey(context), emptyDownloadLibrarySnapshot())
        // 让后台刷新复用已有扫描，避免它抢先发布新文件
        catalog.holdRefresh()
        song = SongItem(
            id = 618L, name = "Song", artist = "Artist", album = "Netease",
            albumId = 0L, durationMs = 1_000L, coverUrl = null,
            channelId = "netease", audioId = "618",
            localFilePath = File(directory.root, "old/Song.mp3").absolutePath
        )
    }

    @After
    fun tearDown() = runBlocking {
        catalog.restore()
        cache.invalidate()
        (ManagedDownloadStorage.snapshotJobsForTest() - previousJobs).forEach { it.cancelAndJoin() }
        ManagedDownloadStorage.settingsForTest().updateDirectoryUri(previousDirectory)
        harness.tearDown()
    }

    @Test
    fun `a missing queue path finds the moved download despite an empty cached index`() = runBlocking {
        val moved = publishAudio()

        val result = coordinator.resolvePermittedLocalPlayback(context, song, song.localFilePath)

        assertEquals(LocalPlaybackReferenceResolution.Playable(Uri.fromFile(moved).toString()), result)
        assertEquals("tags follow it too", Uri.fromFile(moved).toString(),
            coordinator.resolveLocalWriteUri(context, song, requireNotNull(song.localFilePath)))
    }

    @Test
    @LooperMode(LooperMode.Mode.PAUSED)
    @Config(instrumentedPackages = ["moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator"])
    fun `a missing download is looked up again exactly when the 1500 ms cooldown expires`() = runBlocking {
        val root = ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context).dir
        val staging = directory.newFolder("incoming")
        val audio = publishAudio(staging)
        val moves = requireNotNull(staging.listFiles()).map { it to File(root, it.name) }
        assertEquals(2, moves.size)
        assertEquals(LocalPlaybackReferenceResolution.Missing,
            coordinator.resolvePermittedLocalPlayback(context, song, song.localFilePath))
        moves.forEach { (source, target) -> check(source.renameTo(target)) }

        ShadowSystemClock.advanceBy(Duration.ofMillis(1_499))
        val retry = coordinator.resolvePermittedLocalPlayback(context, song, song.localFilePath)

        assertEquals(LocalPlaybackReferenceResolution.Missing, retry)
        assertNull(ManagedDownloadStorage.peekDownloadedAudio(song))

        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        val found = coordinator.resolvePermittedLocalPlayback(context, song, song.localFilePath)
        assertEquals(LocalPlaybackReferenceResolution.Playable(Uri.fromFile(File(root, audio.name)).toString()), found)
    }

    @Test
    fun `a ready catalog can recover a missing song from the saved download index`() = runBlocking {
        val moved = publishAudio()
        val saved = ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh = true)
        (ManagedDownloadStorage.snapshotJobsForTest() - previousJobs).forEach { it.cancelAndJoin() }
        assertTrue(ManagedDownloadSnapshotRoomStore(context).persist(cache.currentKey(context), saved))
        cache.invalidate()
        GlobalDownloadManager.downloadedSongCatalog.markReady()
        assertNull(GlobalDownloadManager.findDownloadedSongCached(song))
        assertNull(ManagedDownloadStorage.peekDownloadedAudio(song))

        val indexed = withContext(Dispatchers.IO) { coordinator.mayHaveIndexedLocalDownload(context, song) }

        assertTrue(indexed)
        assertEquals(moved.absolutePath, ManagedDownloadStorage.peekDownloadedAudio(song)?.localFilePath)
    }

    private fun publishAudio(
        root: File = ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context).dir
    ): File {
        val audio = File(root, "Song.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        File(root, audio.name + METADATA_SUFFIX).writeText(
            """{"stableKey":"618|netease|","songId":618,"channelId":"netease","audioId":"618","downloadFinalized":true}"""
        )
        return audio
    }
}
