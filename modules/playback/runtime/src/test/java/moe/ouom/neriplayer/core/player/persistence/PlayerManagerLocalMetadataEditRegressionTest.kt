package moe.ouom.neriplayer.core.player.persistence

import android.app.Application
import android.content.ContentResolver
import android.content.UriPermission
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.StructStat
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.service.notification.serviceNotificationTitle
import moe.ouom.neriplayer.core.player.service.presentation.serviceMetadataText
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerEnvironment
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.testing.FakeListenTogetherAccess
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
import moe.ouom.neriplayer.data.local.media.curation.LocalCoverBaselineInspector
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.LocalLyricsScanMetadata
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaCoverAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaDownloadAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.platform.youtube.repository.YouTubeMusicPlaybackRepository
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Answers
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.spy
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.FileDescriptor
import java.net.URI
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import moe.ouom.neriplayer.core.player.url.resolve.LocalPlaybackResolverFixture
import moe.ouom.neriplayer.core.player.url.resolve.LocalPlaybackUrlsLibraryCopyTest.FakeDownloads
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.StoragePermissionFallback
import moe.ouom.neriplayer.data.model.playback.StoragePermissionScope
import moe.ouom.neriplayer.data.model.playback.storage.PlayerLocalPlaybackResolution

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PlayerManagerLocalMetadataEditRegressionTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val manager = PlayerManager
    private val previousQueue = manager.currentQueueSnapshot()
    private val previousCurrentSong = manager.currentSongFlow.value
    private val previousApplication = PlayerManager.engine.applicationForTest
    private val previousEnvironment = PlayerDependencies.replaceForTest(null)
    private val previousMediaAccess = LocalMediaHostAccess.replaceForTest(null)
    private val repositoryField = LocalPlaylistRepository::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
    private val previousRepository = repositoryField.get(null)
    private lateinit var application: Application
    private lateinit var repositories: PlayerRepositoryDependencies
    private var lyricProbeFailure: RuntimeException? = null
    private var lyricProbeCount = 0
    private var denyLocalPlayback = false
    private val anotherDownload = "/music/another download.mp3"
    private var managedDownloadCached = false
    private var editSourceContext: ResolvedLocalMediaSource? = null

    @Before
    fun setUp() {
        application = spy(ApplicationProvider.getApplicationContext<Application>())
        doReturn(temporaryFolder.root).`when`(application).filesDir
        repositories = mock(PlayerRepositoryDependencies::class.java)
        `when`(repositories.playHistoryRepo).thenReturn(mock(PlayHistoryRepository::class.java))
        `when`(repositories.playlistUsageRepo).thenReturn(mock(PlaylistUsageRepository::class.java))
        `when`(repositories.youtubeMusicPlaybackRepository).thenReturn(mock(YouTubeMusicPlaybackRepository::class.java))
        val downloads = mock(PlayerDownloadAccess::class.java, Answer { invocation ->
            when (invocation.method.name) {
                "resolveLocalWriteUri" -> {
                    editSourceContext = invocation.getArgument(3)
                    if (denyLocalPlayback) null else invocation.getArgument<String?>(2)
                }
                // 播放时可以换成刚下载好的另一个文件，写文件不能跟着换
                "resolvePermittedLocalPlaybackUri" -> anotherDownload
                "downloadedSongs" -> emptyList<SongItem>()
                "hasDownloadedSongCached" -> managedDownloadCached
                else -> Answers.RETURNS_DEFAULTS.answer(invocation)
            }
        })
        PlayerDependencies.install(PlayerEnvironment(
            application, repositories, downloads,
            FakeListenTogetherAccess(), mock(PlayerPresentationHost::class.java),
            { false }, { Job().apply { complete() } }
        ))
        val mediaDownloads = mock(LocalMediaDownloadAccess::class.java, Answer { invocation ->
            if (invocation.method.name == "resolveManagedAudioDisplayName") {
                lyricProbeCount++
                lyricProbeFailure?.let { throw it }
            }
            Answers.RETURNS_DEFAULTS.answer(invocation)
        })
        LocalMediaHostAccess.bind(mediaDownloads, mock(LocalMediaCoverAccess::class.java), CrashLogCleanup { false })
        val repository = mock(LocalPlaylistRepository::class.java, Answer { invocation ->
            if (invocation.method.name == "nextUserLyricSyncRevision") 1L
            else Answers.RETURNS_DEFAULTS.answer(invocation)
        })
        `when`(repository.playlists).thenReturn(MutableStateFlow(emptyList<LocalPlaylist>()))
        repositoryField.set(null, repository)
        manager.engine.installForTest(application = application)
        manager.nowPlaying.publishCurrentSong(null)
        manager.statePersistenceCoordinator.close()
        LocalMediaSupport.clearLyricsLookupCache()
    }

    @After
    fun tearDown() {
        LocalMediaSupport.clearLyricsLookupCache()
        manager.publishCurrentQueue(previousQueue.playlist, previousQueue.currentIndex)
        manager.nowPlaying.publishCurrentSong(previousCurrentSong)
        PlayerManager.engine.installForTest(application = previousApplication)
        repositoryField.set(null, previousRepository)
        PlayerDependencies.replaceForTest(previousEnvironment)
        LocalMediaHostAccess.replaceForTest(previousMediaAccess)
        manager.statePersistenceCoordinator.reopen()
    }

    @Test
    fun `local metadata editing uses a readable source instead of an inaccessible media store reference`() = runTest {
        val audio = temporaryFolder.newFile("editable-source.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(mediaUri = "content://media/external/audio/media/7")

        val writable = manager.localAssets.resolveLocalSidecarWriteSong(song)

        assertEquals(audio.absolutePath, writable?.mediaUri)
        assertEquals(audio.absolutePath, writable?.localFilePath)
        assertEquals(song.id, writable?.id)
        assertEquals(song.localFileName, writable?.localFileName)
    }

    @Test
    fun `tags are written to the song's own file and not to the one playback would take`() = runTest {
        val song = localSong(temporaryFolder.newFile("own file.mp3").apply { writeText("audio") }.path)
        manager.publishCurrentQueue(listOf(song), 0)

        withSuccessfulAssetWrite { writes ->
            assertTrue(manager.updateSongCustomInfo(song, null, "Edited title", null, writeLocalMetadata = true))
            assertEquals(listOf(song.localFilePath), writes.map { it.localFilePath })
        }
    }

    @Test
    fun `local metadata editing keeps the completion gate for a recovered source`() = runTest {
        val audio = temporaryFolder.newFile("blocked-editable-source.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(mediaUri = "content://media/external/audio/media/7")
        denyLocalPlayback = true

        assertNull(manager.localAssets.resolveLocalSidecarWriteSong(song))
    }

    @Test
    fun `a downloaded song that falls back to Netease reports the original revoked reference`() = runTest {
        val reference = "content://provider/document/song.flac"
        val remote = SongItem(7L, "song", "artist", "Netease", 0L, 180_000L, null, channelId = "netease", audioId = "7")
        val local = remote.copy(mediaUri = reference, sourceStableKey = "7|netease|")
        // 只有确认不是手动导入的文件，才允许改用在线音源
        assertEquals(false, LocalPlaylistRepository.peekExplicitLocalFileReference(reference))
        val downloads = FakeDownloads(PlayerLocalPlaybackResolution.NotIndexed) {
            PlayerLocalPlaybackResolution.PermissionLost("revoked")
        }
        val playback = LocalPlaybackResolverFixture(downloads)
        val stream = SongUrlResult.Success("https://cdn.test/song.flac")
        `when`(playback.mediaItems.computeCacheKey(remote, youtubePreferM4aOverride = false)).thenReturn("netease-7")
        `when`(playback.prefetch.consume("netease-7", remote)).thenReturn(stream)

        assertEquals(stream, playback.resolver.resolveSongUrl(local))

        assertEquals(listOf(remote), downloads.indexedSongs)
        val lost = PlayerEvent.StoragePermissionLost(StoragePermissionScope.LOCAL_MEDIA, StoragePermissionFallback.STREAMING, reference)
        assertEquals(listOf(lost), playback.events)
    }

    @Test
    fun `local metadata editing carries verified folder provenance through the download host`() = runTest {
        val original = "content://media/external/audio/media/7"
        val song = localSong("/storage/emulated/0/Music/Album/song.mp3").copy(
            mediaUri = original, channelId = "netease", audioId = "7", sourceStableKey = "7|netease|"
        )
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Music")
        val document = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:Music/Album/song.mp3")
        val resolver = mock(ContentResolver::class.java)
        val permission = mock(UriPermission::class.java)
        doReturn(resolver).`when`(application).contentResolver
        doReturn(listOf(permission)).`when`(resolver).persistedUriPermissions
        doReturn(tree).`when`(permission).uri
        doReturn(true).`when`(permission).isReadPermission
        doReturn(mock(AssetFileDescriptor::class.java)).`when`(resolver).openAssetFileDescriptor(document, "r")
        doAnswer {
            MatrixCursor(arrayOf("_data")).apply { addRow(arrayOf(song.localFilePath)) }
        }.`when`(resolver).query(eq(Uri.parse(original)), any(), any(), any(), any())

        val writable = manager.localAssets.resolveLocalSidecarWriteSong(song)

        assertEquals(document.toString(), writable?.mediaUri)
        val sourceContext = requireNotNull(editSourceContext)
        assertEquals(document.toString(), sourceContext.reference)
        assertEquals(original, sourceContext.anchorFor(song, sourceContext.reference))
        assertNull(sourceContext.anchorFor(song.copy(id = 8L), sourceContext.reference))

        val restored = manager.localAssets.resolveLocalSidecarWriteSong(song.copy(localFileName = null))
        assertEquals(document.toString(), restored?.mediaUri)
        assertNull(restored?.localFileName)
    }

    @Test
    fun `sidecars use the verified local alias through the download gate when media store is readable`() = runTest {
        val audio = temporaryFolder.newFile("same source.flac").apply { writeText("audio") }
        val item = Uri.parse("content://media/external/audio/media/7")
        val resolver = mock(ContentResolver::class.java)
        doReturn(resolver).`when`(application).contentResolver
        doReturn(mock(AssetFileDescriptor::class.java)).`when`(resolver).openAssetFileDescriptor(item, "r")
        doAnswer {
            MatrixCursor(arrayOf("_data")).apply { addRow(arrayOf(audio.path)) }
        }.`when`(resolver).query(eq(item), any(), any(), any(), any())
        val song = localSong(audio.path).copy(mediaUri = item.toString())
        val writable = manager.localAssets.resolveLocalSidecarWriteSong(song)

        assertEquals(audio.path, writable?.mediaUri)
        assertEquals(item.toString(), editSourceContext?.anchorFor(song, audio.path))
        denyLocalPlayback = true
        assertNull(manager.localAssets.resolveLocalSidecarWriteSong(song))
    }

    @Test
    fun `missing media store filenames use the display name rather than the row id`() = runTest {
        val uri = Uri.parse("content://media/external/audio/media/7")
        val resolver = mock(ContentResolver::class.java)
        doReturn(resolver).`when`(application).contentResolver
        doReturn(mock(AssetFileDescriptor::class.java)).`when`(resolver).openAssetFileDescriptor(uri, "r")
        doAnswer {
            MatrixCursor(arrayOf("_display_name")).apply { addRow(arrayOf("实际文件名.flac")) }
        }.`when`(resolver).query(eq(uri), any(), any(), any(), any())
        val song = localSong(uri.toString()).copy(localFileName = null)

        assertEquals("实际文件名.flac", manager.localAssets.resolveLocalSidecarWriteSong(song)?.localFileName)
    }

    @Test
    fun `single song edits publish verified sidecars even when embedding is unavailable`() = runTest {
        val song = localSong(temporaryFolder.newFile("song.wav").path)
        manager.publishCurrentQueue(listOf(song), 0)
        val previousWrite = manager.localAssets.replaceWriteForTest { _, _, _, _, _ ->
            LocalMediaMetadataWriteOutcome.SIDECAR_ONLY
        }
        try {
            assertTrue(manager.updateSongCustomInfo(song, null, "Edited title", null, writeLocalMetadata = true))
            assertEquals("Edited title", manager.currentPlaylist.single().customName)
        } finally {
            manager.localAssets.replaceWriteForTest(previousWrite)
        }
    }

    @Test
    fun `tags written while the song is being looked up do not cost its start position`() = runTest {
        val song = localSong(temporaryFolder.newFile("looked-up.mp3").apply { writeText("audio") }.path)
        assertPlaybackSurvivesTagWrite(listOf(song), 0)
    }

    @Test
    fun `tags written while a later copy of a repeated song plays do not stop it`() = runTest {
        val song = localSong(temporaryFolder.newFile("twice.mp3").apply { writeText("audio") }.path)
        val other = localSong(temporaryFolder.newFile("between.mp3").apply { writeText("audio") }.path).copy(id = song.id + 1L)

        assertPlaybackSurvivesTagWrite(listOf(song, other, song.copy()), 2)

        assertEquals("the copy that was playing goes on", 2, manager.currentIndex)
    }

    @Test
    fun `a new title shows on every copy of a repeated song, also on the later one that plays`() = runTest {
        val song = localSong(temporaryFolder.newFile("repeated.wav").path)
        val other = localSong(temporaryFolder.newFile("other.wav").path).copy(id = song.id + 1L)
        manager.publishCurrentQueue(listOf(song, other, song.copy()), 2)
        withSidecarOnlyWrite {
            assertTrue(manager.updateSongCustomInfo(song, null, "Edited title", null, writeLocalMetadata = true))
        }

        assertEquals(listOf("Edited title", null, "Edited title"), manager.currentPlaylist.map { it.customName })
        assertEquals(2, manager.currentIndex)
    }

    @Test
    fun `turning shuffle off after a rename still goes on from the copy that plays`() = runTest {
        val song = localSong(temporaryFolder.newFile("renamed.wav").path)
        val (second, last) = listOf("second.wav", "last.wav").mapIndexed { index, name ->
            localSong(temporaryFolder.newFile(name).path).copy(id = song.id + 1L + index)
        }
        manager.publishCurrentQueue(listOf(song, second, song.copy(), last), 2)
        manager.queueStore.setLocalShuffle(true, manager.currentPlaylist[2]) { it.reverse() }
        try {
            withSidecarOnlyWrite {
                assertTrue(manager.updateSongCustomInfo(song, null, "Edited title", null, writeLocalMetadata = true))
            }
            manager.queueStore.setLocalShuffle(false, manager.currentPlaylist[manager.currentIndex])

            assertEquals(listOf("Edited title", null, "Edited title", null), manager.currentPlaylist.map { it.customName })
            assertEquals("the later copy plays, so the last song comes next", 2, manager.currentIndex)
        } finally {
            manager.queueStore.setShuffleMode(false, clearRestore = true)
        }
    }

    @Test
    fun `renaming a song that is queued online and downloaded leaves each copy where it plays from`() = runTest {
        configurePlaybackStats()
        val file = temporaryFolder.newFile("downloaded.wav").path
        val online = localSong(file).copy(
            album = "Netease", mediaUri = null, localFilePath = null, localFileName = null, channelId = "netease", audioId = "7"
        )
        val downloaded = online.copy(
            mediaUri = file, localFilePath = file, localFileName = "downloaded.wav", durationMs = 2_000L, sourceStableKey = online.stableKey()
        )
        val other = localSong(temporaryFolder.newFile("between.wav").path).copy(id = online.id + 1L)
        assertEquals("both are the same song", online.identity(), downloaded.identity())

        for (queue in listOf(listOf(online, other, downloaded), listOf(downloaded, other, online))) {
            manager.publishCurrentQueue(queue, 2)
            manager.nowPlaying.publishCurrentSong(queue[2])
            withSidecarOnlyWrite {
                assertTrue(manager.updateSongCustomInfo(queue[2], null, "Edited title", null, writeLocalMetadata = true))
            }

            val shown = manager.currentPlaylist
            assertEquals(listOf("Edited title", null, "Edited title"), shown.map { it.customName })
            assertEquals(queue.map(::source), shown.map(::source))
            assertEquals("the playing song keeps its own source", source(queue[2]), source(requireNotNull(manager.currentSongFlow.value)))
        }
    }

    private fun source(song: SongItem): List<Any?> =
        listOf(song.mediaUri, song.localFilePath, song.localFileName, song.channelId, song.audioId, song.sourceStableKey, song.durationMs)

    private suspend fun withSidecarOnlyWrite(block: suspend () -> Unit) {
        val previousWrite = manager.localAssets.replaceWriteForTest { _, _, _, _, _ -> LocalMediaMetadataWriteOutcome.SIDECAR_ONLY }
        try {
            block()
        } finally {
            manager.localAssets.replaceWriteForTest(previousWrite)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.assertPlaybackSurvivesTagWrite(queue: List<SongItem>, index: Int) {
        val song = queue[index]
        manager.publishCurrentQueue(queue, index)
        manager.nowPlaying.publishCurrentSong(song)
        assertTagsKeepStartPosition(song)
    }

    @Test
    fun `tags written to a download go on playing it behind its online copy`() = runTest {
        val (online, file) = queueDownloadBehindOnlineCopy()
        assertTagsKeepStartPosition(file)
        assertEquals(1 to file, manager.currentQueueSnapshot().currentIndex to manager.currentSongFlow.value)

        // 边写边往队列里加歌
        assertTagsKeepStartPosition(file) { manager.queueStore.update { PlayerQueueSnapshot.from(listOf(online.copy(id = 8L, audioId = "8")) + it.playlist, 2) } }
        assertEquals(2 to file, manager.currentQueueSnapshot().currentIndex to manager.currentSongFlow.value)
    }

    @Test
    fun `tags written to a download do not start another copy when the download left the queue`() = runTest {
        val (online, file) = queueDownloadBehindOnlineCopy()
        for (left in listOf(online, secondDownload(file))) {
            manager.publishCurrentQueue(listOf(left, file), 1)
            writeTagsWhilePlaying(file, { manager.publishCurrentQueue(listOf(left), 0) }) {
                assertFalse("started ${left.mediaUri}", manager.playbackAttempt.isPendingMediaLoadActive())
                assertEquals(file, manager.currentSongFlow.value)
            }
        }
    }

    private suspend fun TestScope.assertTagsKeepStartPosition(song: SongItem, duringWrite: () -> Unit = {}) =
        writeTagsWhilePlaying(song, duringWrite) {
            assertTrue(manager.playbackAttempt.isPendingMediaLoadActive())
            assertEquals(42_000L, manager.playbackPositionFlow.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.writeTagsWhilePlaying(song: SongItem, duringWrite: () -> Unit, afterWrite: () -> Unit) {
        val previousScopes = manager.mainScope to manager.ioScope
        val previousPlayer = manager.engine.playerForTest
        val previousPosition = manager.playbackPositionFlow.value
        val attempt = manager.playbackAttempt.snapshotForTest()
        manager.engine.installForTest(player = FakeExoPlayer().apply { mediaItem = null }.player)
        manager.runtimeSession.installForTest(mainScope = backgroundScope, ioScope = backgroundScope)
        manager.playbackAttempt.beginMediaLoad(42_000L)
        manager.playbackResume.updateResumeRequested(true)
        try {
            val outcome = manager.localAssets.writeLocalEditableMetadata(
                song, writeCover = false, writeLyrics = false,
                writeMetadata = { _, _, _, _, _ -> LocalMediaMetadataWriteOutcome.SUCCESS.also { duringWrite() } }
            )

            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, outcome)
            afterWrite()
        } finally {
            manager.playbackResume.updateResumeRequested(false)
            manager.playbackAttempt.restoreForTest(attempt)
            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, previousPosition)
            manager.runtimeSession.installForTest(mainScope = previousScopes.first, ioScope = previousScopes.second)
            manager.engine.installForTest(player = previousPlayer)
        }
    }

    @Test
    fun `taking back the artist a mod changed keeps the mod's title out of what is saved`() = runTest {
        val song = localSong(temporaryFolder.newFile("shown.wav").path).copy(
            id = 71_001L, name = "Song (Official Video)", artist = "Artist - Topic", originalArtist = "Artist - Topic"
        )
        val shown = SongLabels.remember(song, song.copy(name = "Song", artist = "Artist"))
        manager.publishCurrentQueue(listOf(shown), 0)
        val previousWrite = manager.localAssets.replaceWriteForTest { _, _, _, _, _ -> LocalMediaMetadataWriteOutcome.SIDECAR_ONLY }
        try {
            assertTrue(manager.updateSongCustomInfo(shown, null, null, null, restoreBaseArtist = true, writeLocalMetadata = true))
            val edited = manager.currentPlaylist.single()
            assertEquals(listOf("Song", "Artist - Topic"), listOf(edited.name, edited.artist))
            assertEquals(listOf(song.name, song.artist), SongLabels.original(edited).let { listOf(it.name, it.artist) })
            assertEquals("files get the song's own title", song.name, manager.localAssets.resolveLocalSidecarWriteSong(edited)?.name)
        } finally {
            manager.localAssets.replaceWriteForTest(previousWrite)
        }
    }

    @Test
    fun `verified lyric sidecars reach the catalog even if the playback session has ended`() = runTest {
        val song = localSong(temporaryFolder.newFile("song.wav").path)
        manager.publishCurrentQueue(listOf(song), 0)
        val previousIoScope = manager.ioScope
        manager.runtimeSession.installForTest(ioScope = CoroutineScope(Job().apply { cancel() }))
        val previousWrite = manager.localAssets.replaceWriteForTest { _, _, _, _, _ ->
            LocalMediaMetadataWriteOutcome.SIDECAR_ONLY
        }
        try {
            assertTrue(manager.updateSongLyricsAndTranslation(song, "New lyric", null, writeLocalMetadata = true))
            val updated = manager.currentPlaylist.single()
            assertEquals("New lyric", updated.matchedLyric)
            val update = mockingDetails(repositoryField.get(null)).invocations
                .single { it.method.name == "updateSongMetadata" }
            assertEquals(listOf(song, updated), update.arguments.take(2))
            verify(repositories.playHistoryRepo).updateSongMetadata(song, updated, triggerSync = true)
        } finally {
            manager.localAssets.replaceWriteForTest(previousWrite)
            manager.runtimeSession.installForTest(ioScope = previousIoScope)
        }
    }

    @Test
    fun `failed single song writes never publish uncommitted edits`() = runTest {
        val song = localSong(temporaryFolder.newFile("song.mp3").path)
        manager.publishCurrentQueue(listOf(song), 0)
        val previousWrite = manager.localAssets.replaceWriteForTest { _, _, _, _, _ ->
            LocalMediaMetadataWriteOutcome.FAILED
        }
        try {
            assertFalse(manager.updateSongCustomInfo(song, null, "Edited title", null, writeLocalMetadata = true))
            assertFalse(manager.updateSongLyricsAndTranslation(song, "New lyric", null, writeLocalMetadata = true))
            assertEquals(song, manager.currentPlaylist.single())
            assertEquals(0, metadataRepositoryWrites())
        } finally {
            manager.localAssets.replaceWriteForTest(previousWrite)
        }
    }

    @Test
    fun `unchanged app-only title and artist edits still reach an explicitly requested file write`() = runTest {
        val audio = temporaryFolder.newFile("retry-title.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)
        withRegularFileDescriptors {
            assertTrue(manager.updateSongCustomInfo(song, null, "Edited song", "Edited artist"))
        }
        val edited = manager.currentPlaylist.single()

        withSuccessfulAssetWrite { writes ->
            repeat(2) {
                assertTrue(manager.updateSongCustomInfo(
                    edited, null, "Edited song", "Edited artist", writeLocalMetadata = true
                ))
            }

            assertEquals(2, writes.size)
            writes.forEach { written ->
                assertEquals("Edited song", written.customName)
                assertEquals("Edited artist", written.customArtist)
                assertEquals("song", written.originalName)
                assertEquals("artist", written.originalArtist)
            }
        }
    }

    @Test
    fun `title and artist edits do not inspect untouched local lyrics`() = runTest {
        val audio = temporaryFolder.newFile("title-without-lyric-probe.mp3").apply { writeText("audio") }
        val song = localSong(audio.path)
        manager.publishCurrentQueue(listOf(song), 0)

        withRegularFileDescriptors {
            assertTrue(manager.updateSongCustomInfo(song, null, "Edited title", "Edited artist"))
        }

        assertEquals(0, lyricProbeCount)
        assertNull(manager.currentPlaylist.single().originalLyric)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `first restore stays visible after an older local playback hydration finishes`() = runTest {
        val playbackStats = mock(PlaybackStatsRepository::class.java)
        `when`(playbackStats.statsClearedAtFlow).thenReturn(MutableStateFlow(0L))
        `when`(repositories.playbackStatsRepo).thenReturn(playbackStats)
        val audio = temporaryFolder.newFile("late-playback-hydration.mp3").apply { writeText("audio") }
        val originalCover = cover("original-playback.png", Color.RED).toURI().toString()
        val editedCover = cover("edited-playback.png", Color.BLUE).toURI().toString()
        val originalLyric = "[00:01.00]original lyric"
        val song = localSong(audio.path).copy(
            name = "Original title", artist = "Original artist", coverUrl = originalCover,
            customName = "Edited title", customArtist = "Edited artist", customCoverUrl = editedCover,
            originalName = "Original title", originalArtist = "Original artist", originalCoverUrl = originalCover,
            matchedLyric = "[00:01.00]edited lyric", matchedTranslatedLyric = "edited translation",
            matchedRomanizedLyric = "edited romanization", originalLyric = originalLyric,
            originalTranslatedLyric = "original translation", originalRomanizedLyric = "original romanization",
            lyricSyncEdited = true
        )
        File(audio.path + ".npmeta.json").writeText(JSONObject()
            .put("name", song.name).put("artist", song.artist).put("coverUrl", originalCover)
            .put("customName", song.customName).put("customArtist", song.customArtist)
            .put("customCoverUrl", editedCover).put("coverPath", editedCover)
            .put("originalName", song.originalName).put("originalArtist", song.originalArtist)
            .put("originalCoverUrl", originalCover).put("originalLyric", originalLyric)
            .put("originalTranslatedLyric", song.originalTranslatedLyric)
            .put("originalRomanizedLyric", song.originalRomanizedLyric)
            .put("matchedLyric", song.matchedLyric).put("matchedTranslatedLyric", song.matchedTranslatedLyric)
            .put("matchedRomanizedLyric", song.matchedRomanizedLyric).put("sourceModifiedAtMs", 123L)
            .toString())
        manager.publishCurrentQueue(listOf(song), 0)
        manager.nowPlaying.publishCurrentSong(song)
        managedDownloadCached = true
        val main = HeldPlaybackMainDispatcher()
        val hydrationLifetime = SupervisorJob()
        val previousIoScope = manager.ioScope
        manager.runtimeSession.installForTest(ioScope = CoroutineScope(hydrationLifetime + Dispatchers.IO + CoroutineExceptionHandler { _, failure ->
            main.publicationQueued.completeExceptionally(failure)
        }))
        Dispatchers.setMain(main)
        try {
            manager.songPlaybackStart.hydration.hydrate(0, song, manager.playbackRequestToken)
            main.publicationQueued.await()
            val hydration = hydrationLifetime.children.single()

            withRegularFileDescriptors {
                assertTrue(manager.lyricPersistence.updateSongLyricsAndTranslationImpl(
                    song, originalLyric, song.originalTranslatedLyric, song.originalRomanizedLyric,
                    persistLocalSidecars = true, syncDownloadedMetadata = false
                ))
                assertTrue(manager.updateSongCustomInfo(
                    manager.currentPlaylist.single(), originalCover, song.originalName, song.originalArtist,
                    restoreBaseCover = true, restoreBaseName = true, restoreBaseArtist = true,
                    restoreBaseLyrics = true, clearMatchedMetadata = true
                ))
            }
            val expected = listOf(
                "Original title", "Original artist", originalCover, originalLyric,
                "original translation", "original romanization", "Original title", "Original artist"
            )
            assertEquals(expected, playbackDisplayFields(requireNotNull(manager.currentSongFlow.value)))
            assertEquals("Original title", LocalMediaSupport.readLocalMetadataSidecarFast(
                application, manager.currentPlaylist.single()
            )?.name)

            main.release()
            hydration.join()

            assertEquals(expected, playbackDisplayFields(requireNotNull(manager.currentSongFlow.value)))
            assertEquals(expected, playbackDisplayFields(manager.currentPlaylist.single()))
        } finally {
            hydrationLifetime.cancel()
            main.release()
            hydrationLifetime.join()
            manager.runtimeSession.installForTest(ioScope = previousIoScope)
            Dispatchers.resetMain()
        }
    }

    private fun playbackDisplayFields(song: SongItem): List<String?> = listOf(
        song.displayName(), song.displayArtist(), song.displayCoverUrl(), song.matchedLyric,
        song.matchedTranslatedLyric, song.matchedRomanizedLyric, serviceNotificationTitle(song),
        serviceMetadataText(song, ExternalBluetoothLyricPayload(), null, false).artist
    )

    private class HeldPlaybackMainDispatcher : CoroutineDispatcher() {
        val publicationQueued = CompletableDeferred<Unit>()
        private val pending = ConcurrentLinkedQueue<Runnable>()
        @Volatile private var released = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (released) {
                block.run()
                return
            }
            pending.add(block)
            publicationQueued.complete(Unit)
        }

        fun release() {
            released = true
            while (true) (pending.poll() ?: return).run()
        }
    }

    @Test
    fun `local playback hydration still publishes untouched metadata`() = runTest {
        val song = songAwaitingPlaybackHydration("untouched")
        withHeldLocalPlaybackHydration(song) { main, hydration ->
            main.release()
            hydration.join()

            assertEquals("Hydrated title", manager.currentSongFlow.value?.displayName())
            assertEquals("Hydrated artist", manager.currentPlaylist.single().displayArtist())
            assertEquals(1, metadataRepositoryWrites())
        }
    }

    @Test
    fun `local playback hydration skips a superseded playback request`() = runTest {
        val song = songAwaitingPlaybackHydration("superseded")
        val previousToken = manager.playbackRequestToken
        try {
            withHeldLocalPlaybackHydration(song) { main, hydration ->
                manager.playbackAttempt.advanceRequestToken()
                main.release()
                hydration.join()

                assertEquals(song, manager.currentSongFlow.value)
                assertEquals(song, manager.currentPlaylist.single())
                assertEquals(0, metadataRepositoryWrites())
            }
        } finally {
            manager.playbackAttempt.overrideForTest { copy(requestToken = previousToken) }
        }
    }

    @Test
    fun `same value explicit file write invalidates an older local playback hydration`() = runTest {
        val song = songAwaitingPlaybackHydration("same-value")
        withHeldLocalPlaybackHydration(song) { main, hydration ->
            withSuccessfulAssetWrite {
                assertTrue(manager.updateSongCustomInfo(song, null, null, null, writeLocalMetadata = true))
            }
            assertEquals(song, manager.currentPlaylist.single())
            assertTrue(song !== manager.currentPlaylist.single())
            main.release()
            hydration.join()

            assertEquals(song, manager.currentSongFlow.value)
            assertEquals(song, manager.currentPlaylist.single())
            assertEquals(1, metadataRepositoryWrites())
        }
    }

    @Test
    fun `queued external metadata hydration cannot overwrite a later restored playback song`() = runTest {
        val audio = temporaryFolder.newFile("external-stale.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(
            customName = "Edited title", originalName = "song", originalArtist = "artist",
            originalCoverUrl = "", originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        withHeldExternalHydration(song, song.copy(name = "Stale title", customName = "Edited title")) { pending, hydration ->
            withRegularFileDescriptors {
                assertTrue(manager.updateSongCustomInfo(
                    song, null, "song", "artist", restoreBaseName = true, restoreBaseArtist = true
                ))
            }
            val restored = manager.currentPlaylist.single()
            assertEquals("song", restored.displayName())
            pending.release()
            hydration.join()

            assertEquals(restored, manager.currentSongFlow.value)
            assertEquals(restored, manager.currentPlaylist.single())
            assertEquals(1, metadataRepositoryWrites())
        }
    }

    @Test
    fun `queued external metadata hydration accepts an unchanged equal playback snapshot`() = runTest {
        val song = localSong("/fixture/external.mp3")
        val hydrated = song.copy(name = "Hydrated external")
        withHeldExternalHydration(song, hydrated, requestSong = song.copy()) { pending, hydration ->
            pending.release()
            hydration.join()

            assertEquals(hydrated, manager.currentSongFlow.value)
            assertEquals(hydrated, manager.currentPlaylist.single())
            assertEquals(1, metadataRepositoryWrites())
        }
    }

    @Test
    fun `external metadata hydration still persists a song outside the playback queue`() = runTest {
        val song = localSong("/fixture/off-queue.mp3")
        val hydrated = song.copy(name = "Hydrated catalog title")
        withHeldExternalHydration(song, hydrated, inPlayback = false) { pending, hydration ->
            pending.release()
            hydration.join()

            assertTrue(manager.currentPlaylist.isEmpty())
            assertNull(manager.currentSongFlow.value)
            val update = mockingDetails(repositoryField.get(null)).invocations
                .single { it.method.name == "updateSongsMetadata" }
            assertEquals(listOf(song to hydrated), update.arguments.first())
        }
    }

    @Test
    fun `renaming the download that plays writes its file and is saved as the download`() = runTest {
        val (online, file) = queueDownloadBehindOnlineCopy()
        withSuccessfulAssetWrite { writes ->
            assertTrue(manager.updateSongCustomInfo(file, null, "Edited title", null, writeLocalMetadata = true))
            assertEquals(listOf(file.localFilePath), writes.map { it.localFilePath })
        }

        assertShownOnBothCopies(online, file) { it.customName == "Edited title" }
        verify(repositories.playHistoryRepo).updateSongsMetadata(listOf(file to manager.currentPlaylist[1]), triggerSync = true)
    }

    @Test
    fun `lyrics edited on the download that plays are saved as the download`() = runTest {
        val (online, file) = queueDownloadBehindOnlineCopy()
        assertSavedAsRow(file, 1) { manager.updateSongLyrics(file, "[00:01.00]Line") }
        assertShownOnBothCopies(online, file) { it.matchedLyric == "[00:01.00]Line" }
        assertSavedAsRow(file, 1) { manager.updateSongTranslatedLyrics(file, "[00:01.00]Translated") }
        assertShownOnBothCopies(online, file) { it.matchedTranslatedLyric == "[00:01.00]Translated" }
        withSuccessfulAssetWrite {
            assertSavedAsRow(file, 1) {
                assertTrue(manager.updateSongLyricsAndTranslation(file, "[00:01.00]Both", null, writeLocalMetadata = true))
            }
        }
        assertShownOnBothCopies(online, file) { it.matchedLyric == "[00:01.00]Both" }

        manager.updateUserLyricOffset(file, 300L)
        assertShownOnBothCopies(online, file) { it.userLyricOffsetMs == 300L }
        assertEquals(listOf(file, manager.currentPlaylist[1]), lastUpdate(repositoryField.get(null)))
    }

    @Test
    fun `an edit of the copy that is not playing is saved as that copy and the other one goes on playing`() = runTest {
        val (online, file) = queueDownloadBehindOnlineCopy()
        assertTrue(manager.updateSongCustomInfo(online, null, "Edited title", null))
        assertShownOnBothCopies(online, file) { it.customName == "Edited title" }
        verify(repositories.playHistoryRepo).updateSongsMetadata(listOf(online to manager.currentPlaylist[0]), triggerSync = true)

        for (edit in listOf<suspend () -> Unit>(
            { manager.updateSongLyrics(online, "[00:01.00]Line") },
            { manager.updateSongTranslatedLyrics(online, "[00:01.00]Translated") },
            { manager.updateSongLyricsAndTranslation(online, "[00:01.00]Both", "[00:01.00]Translated") }
        )) assertSavedAsRow(online, 0) { untilSaved(edit) }
        assertShownOnBothCopies(online, file) { it.matchedLyric == "[00:01.00]Both" }
        manager.updateUserLyricOffset(online, 300L)
        assertShownOnBothCopies(online, file) { it.userLyricOffsetMs == 300L }
        assertEquals(listOf(online, manager.currentPlaylist[0]), lastUpdate(repositoryField.get(null)))
    }

    @Test
    fun `after an edit both copies look like the edited one and keep their own original lyrics`() = runTest {
        val (online, file) = downloadAndOnlineCopy()
        configurePlaybackStats()
        manager.publishCurrentQueue(listOf(online.copy(customName = "My title", originalLyric = "from the site"), file), 0)
        manager.nowPlaying.publishCurrentSong(manager.currentPlaylist[0])
        withSuccessfulAssetWrite {
            assertTrue(manager.updateSongCustomInfo(file, null, "Edited title", "Edited artist", writeLocalMetadata = true))
        }

        assertEquals(List(2) { "Edited title" to "Edited artist" }, manager.currentPlaylist.map { it.customName to it.customArtist })
        assertEquals("from the site", manager.currentPlaylist[0].originalLyric)
        assertEquals(listOf(online, file).map(::source), manager.currentPlaylist.map(::source))
        assertSame("the online copy goes on playing", manager.currentPlaylist[0], manager.currentSongFlow.value)
    }

    @Test
    fun `renaming a download is also remembered for the online copy in the queue`() = runTest {
        val (online, file) = downloadAndOnlineCopy()
        configurePlaybackStats()
        val names = OnlineSongInfoStore(temporaryFolder.newFile(), backgroundScope)
        `when`(repositories.onlineSongInfo).thenReturn(names)
        manager.publishCurrentQueue(listOf(online, file.copy(originalLyric = "from the file")), 1)
        manager.nowPlaying.publishCurrentSong(manager.currentPlaylist[1])
        withSuccessfulAssetWrite {
            assertTrue(manager.updateSongCustomInfo(manager.currentPlaylist[1], null, "Edited title", "Edited artist", writeLocalMetadata = true))
        }

        assertEquals("a playlist loaded again shows the new name", "Edited title" to "Edited artist", names.refresh(online).run { customName to customArtist })
        assertNull("not known yet, so nothing of the other copy", manager.currentPlaylist[0].originalLyric)
        assertEquals("from the file", manager.currentPlaylist[1].originalLyric)
    }

    @Test
    fun `embedding lyrics in a download keeps the name remembered for the online copy`() = runTest {
        val (online, file) = downloadAndOnlineCopy()
        configurePlaybackStats()
        val names = OnlineSongInfoStore(temporaryFolder.newFile(), backgroundScope)
        `when`(repositories.onlineSongInfo).thenReturn(names)
        names.remember(online.copy(customName = "My title"))
        manager.publishCurrentQueue(listOf(online, file), 1)
        manager.nowPlaying.publishCurrentSong(manager.currentPlaylist[1])
        withSuccessfulAssetWrite {
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, manager.localAssets.embedLocalSongAssetsImpl(file, replacementLyrics()))
        }

        assertEquals("My title", names.refresh(online).customName)
    }

    @Test
    fun `what a download already has is remembered for the online copy when it is saved again`() = runTest {
        val (online, file) = downloadAndOnlineCopy()
        configurePlaybackStats()
        val names = OnlineSongInfoStore(temporaryFolder.newFile(), backgroundScope)
        `when`(repositories.onlineSongInfo).thenReturn(names)
        names.remember(online.copy(customName = "My title"))
        manager.publishCurrentQueue(listOf(online, file.copy(customArtist = "My artist")), 1)
        manager.nowPlaying.publishCurrentSong(manager.currentPlaylist[1])
        val saved = mutableListOf<Pair<String?, String?>>()
        withSuccessfulAssetWrite {
            for (artist in listOf("My artist", file.artist)) {
                assertTrue(manager.updateSongCustomInfo(manager.currentPlaylist[1], null, null, artist, writeLocalMetadata = true))
                saved += names.refresh(online).run { customName to customArtist }
            }
        }

        assertEquals(listOf("My title" to "My artist", "My title" to null), saved)
    }

    @Test
    fun `a reused MediaStore row cannot redirect an edit to the playing file`() {
        val selected = localSong("/music/A.mp3").copy(mediaUri = "content://media/external/audio/media/7")
        val playing = selected.copy(id = 8L, localFilePath = "/music/B.mp3")
        manager.nowPlaying.publishCurrentSong(playing)
        for (queue in listOf(listOf(playing), emptyList())) {
            manager.publishCurrentQueue(queue, queue.lastIndex)
            assertEquals(selected.localFilePath, manager.localAssets.songToEdit(selected).localFilePath)
        }
    }

    @Test
    fun `bulk embedding skips a reused row and finds the reindexed copy`() = runTest {
        configurePlaybackStats()
        val selected = localSong("/music/A.mp3").copy(mediaUri = "content://media/external/audio/media/7")
        val playing = selected.copy(id = 8L, localFilePath = "/music/B.mp3")
        val current = selected.copy(mediaUri = "content://media/external/audio/media/9")
        manager.publishCurrentQueue(listOf(playing, current), 0)
        manager.nowPlaying.publishCurrentSong(playing)
        withSuccessfulAssetWrite { writes ->
            manager.localAssets.embedLocalSongAssetsImpl(selected, replacementLyrics())
            assertEquals(listOf(current.localFilePath), writes.map { it.localFilePath })
            assertEquals(listOf(current.mediaUri), writes.map { it.mediaUri })
        }
    }

    @Test
    fun `an edit of a download outside the queue goes to its own file and to no other copy's`() = runTest {
        val (online, playing) = queueDownloadBehindOnlineCopy()
        val asked = secondDownload(playing)
        val path = asked.localFilePath
        for (queue in listOf(listOf(online, playing), listOf(online), emptyList())) withSuccessfulAssetWrite { writes ->
            val shown = queue.lastOrNull() ?: online
            manager.publishCurrentQueue(queue, queue.lastIndex)
            manager.nowPlaying.publishCurrentSong(shown)

            assertTrue(manager.updateSongCustomInfo(asked, null, "Edited title", null, writeLocalMetadata = true))
            assertTrue(manager.updateSongLyricsAndTranslation(asked, "[00:01.00]Line", null, writeLocalMetadata = true))
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, manager.localAssets.embedLocalSongAssetsImpl(asked, replacementLyrics()))
            assertEquals("the file that was asked for", listOf(path, path, path), writes.map { it.localFilePath })
            assertEquals("each copy keeps its source", queue.map(::source), manager.currentPlaylist.map(::source))
            assertEquals(source(shown), manager.currentSongFlow.value?.let(::source))
        }
        manager.publishCurrentQueue(listOf(online), 0)
        manager.updateUserLyricOffset(asked, 300L)
        assertEquals("saved for the edited file", listOf(asked, asked.copy(userLyricOffsetMs = 300L)), lastUpdate(repositoryField.get(null)))
    }

    @Test
    fun `an edit of the online copy leaves a download alone when only that is queued`() = runTest {
        val (online, file) = queueDownloadBehindOnlineCopy()
        manager.publishCurrentQueue(listOf(file), 0)
        withSuccessfulAssetWrite { writes ->
            assertTrue(manager.updateSongCustomInfo(online, null, "Edited title", null, writeLocalMetadata = true))
            untilSaved { assertTrue(manager.updateSongLyricsAndTranslation(online, "[00:01.00]Line", null, writeLocalMetadata = true)) }
            assertEquals("no file was asked for", emptyList<SongItem>(), writes)
        }
        manager.updateUserLyricOffset(online, 300L)
        assertEquals("saved for the online copy", listOf(online, online.copy(userLyricOffsetMs = 300L)), lastUpdate(repositoryField.get(null)))
        assertEquals("the edit still shows on the download", listOf("Edited title", "[00:01.00]Line", 300L), manager.currentPlaylist.single().run {
            listOf(customName, matchedLyric, userLyricOffsetMs)
        })
    }

    @Test
    fun `the first lyric edit of a download keeps the lyrics its online copy came with`() = runTest {
        val (online, file) = downloadAndOnlineCopy()
        val shown = online.copy(matchedLyric = "site", matchedTranslatedLyric = "site translated")
        configurePlaybackStats()
        for (edit in listOf<suspend () -> Unit>(
            { manager.updateSongLyrics(file, "Edited") },
            { manager.updateSongTranslatedLyrics(file, "Edited") },
            { withSuccessfulAssetWrite { manager.updateSongLyricsAndTranslation(file, "Edited", "Edited", writeLocalMetadata = true) } }
        )) for (playing in 0..1) {
            manager.publishCurrentQueue(listOf(shown, file), playing)
            manager.nowPlaying.publishCurrentSong(manager.currentPlaylist[playing])
            edit()
            val copies = manager.currentPlaylist
            assertEquals("site" to "site translated", copies[0].originalLyric to copies[0].originalTranslatedLyric)
            assertNull("the lyrics in a file may be edited ones", copies[1].originalLyric?.takeIf { it.isNotEmpty() })
            assertEquals(copies[playing], manager.currentSongFlow.value)
        }
    }

    @Test
    fun `lyrics edited on a download outside the queue leave the original lyrics of each copy alone`() = runTest {
        fun SongItem.originals() = listOf(originalLyric, originalTranslatedLyric, originalRomanizedLyric)
        fun SongItem.withOriginals(text: String) =
            copy(originalLyric = text, originalTranslatedLyric = "$text translated", originalRomanizedLyric = "$text romanized")
        val (online, file) = queueDownloadBehindOnlineCopy()
        val playing = file.withOriginals("playing")
        val asked = secondDownload(file).withOriginals("asked")
        manager.publishCurrentQueue(listOf(online, playing), 1)
        manager.nowPlaying.publishCurrentSong(playing)

        withSuccessfulAssetWrite {
            for (edit in listOf<suspend () -> Unit>(
                { manager.updateSongLyrics(asked, "[00:01.00]Line") },
                { manager.updateSongTranslatedLyrics(asked, "[00:01.00]Translated") },
                { manager.updateSongLyricsAndTranslation(asked, "[00:01.00]Both", null, writeLocalMetadata = true) }
            )) {
                edit()
                assertEquals(playing.originals(), manager.currentPlaylist[1].originals())
                assertEquals(playing.originals(), manager.currentSongFlow.value?.originals())
                val saved = mockingDetails(repositories.playHistoryRepo).invocations
                    .last { it.method.name == "updateSongMetadata" }.arguments[1] as SongItem
                assertEquals("saved for the edited file", asked.localFilePath to asked.originals(), saved.localFilePath to saved.originals())
            }
        }
    }

    @Test
    fun `details read from a download reach it behind its online copy`() = runTest {
        val (online, file) = downloadAndOnlineCopy()
        val hydrated = file.copy(artist = "Hydrated", album = "Real album")
        withHeldExternalHydration(file, hydrated, queue = listOf(online, file)) { pending, hydration ->
            pending.release()
            hydration.join()
            assertEquals(listOf(online, hydrated), manager.currentPlaylist)
            assertEquals(hydrated, manager.currentSongFlow.value)
        }
    }

    private fun downloadAndOnlineCopy(): Pair<SongItem, SongItem> {
        val online = SongItem(
            7L, "song", "artist", "Album", 70L, 180_000L, "https://covers.test/7.jpg", channelId = "netease", audioId = "7"
        )
        val path = temporaryFolder.newFile("downloaded.mp3").apply { writeText("audio") }.path
        val file = online.copy(
            album = "Downloads", mediaUri = path, localFilePath = path, localFileName = "downloaded.mp3", sourceStableKey = online.stableKey()
        )
        assertTrue("both are the same song", online.sameIdentityAs(file))
        return online to file
    }

    /** 同一首歌又下载了一次，是另一个文件 */
    private fun secondDownload(file: SongItem): SongItem {
        val path = temporaryFolder.newFile("second download.mp3").apply { writeText("audio") }.path
        return file.copy(mediaUri = path, localFilePath = path, localFileName = "second download.mp3")
    }

    private fun queueDownloadBehindOnlineCopy(): Pair<SongItem, SongItem> = downloadAndOnlineCopy().also { (online, file) ->
        configurePlaybackStats()
        manager.publishCurrentQueue(listOf(online, file), 1)
        manager.nowPlaying.publishCurrentSong(file)
    }

    /** 改动两份都显示，来源各是各的，放着的仍是下载好的那一份 */
    private fun assertShownOnBothCopies(online: SongItem, file: SongItem, changed: (SongItem) -> Boolean) {
        val shown = manager.currentPlaylist
        assertTrue("the edit is missing: $shown", shown.all(changed))
        assertEquals(listOf(online, file).map(::source), shown.map(::source))
        assertEquals("the download goes on playing", shown[1], manager.currentSongFlow.value)
    }

    /** 在线版的歌词是另开协程存进各处的，等它存完才能看结果 */
    private suspend fun untilSaved(edit: suspend () -> Unit) {
        val lifetime = SupervisorJob()
        val previousScope = manager.ioScope
        manager.runtimeSession.installForTest(ioScope = CoroutineScope(lifetime + Dispatchers.IO))
        try {
            edit()
            lifetime.children.forEach { it.join() }
        } finally {
            lifetime.cancel()
            lifetime.join()
            manager.runtimeSession.installForTest(ioScope = previousScope)
        }
    }

    /** 歌单和播放记录存下的都是要改的 [asked] 和队列里改好的第 [row] 首 */
    private suspend fun assertSavedAsRow(asked: SongItem, row: Int, edit: suspend () -> Unit) {
        edit()
        for (repository in listOf(repositories.playHistoryRepo, repositoryField.get(null))) {
            assertEquals(listOf(asked, manager.currentPlaylist[row]), lastUpdate(repository))
        }
    }

    private fun lastUpdate(repository: Any?): List<SongItem> =
        mockingDetails(checkNotNull(repository)).invocations.last { it.method.name == "updateSongMetadata" }
            .arguments.take(2).map { it as SongItem }

    private fun songAwaitingPlaybackHydration(fileName: String): SongItem {
        val audio = temporaryFolder.newFile("$fileName.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(
            originalName = "song", originalArtist = "artist", originalCoverUrl = "",
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        File(audio.path + ".npmeta.json").writeText(JSONObject()
            .put("name", "Hydrated title").put("artist", "Hydrated artist")
            .put("originalName", "song").put("originalArtist", "artist")
            .put("originalCoverUrl", "").put("originalLyric", "")
            .put("originalTranslatedLyric", "").put("originalRomanizedLyric", "")
            .put("sourceModifiedAtMs", 123L).toString())
        return song
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun withHeldLocalPlaybackHydration(
        song: SongItem,
        block: suspend (HeldPlaybackMainDispatcher, Job) -> Unit
    ) {
        configurePlaybackStats()
        manager.publishCurrentQueue(listOf(song), 0)
        manager.nowPlaying.publishCurrentSong(song)
        managedDownloadCached = true
        val main = HeldPlaybackMainDispatcher()
        val lifetime = SupervisorJob()
        val previousScope = manager.ioScope
        manager.runtimeSession.installForTest(ioScope = CoroutineScope(lifetime + Dispatchers.IO + CoroutineExceptionHandler { _, failure ->
            main.publicationQueued.completeExceptionally(failure)
        }))
        Dispatchers.setMain(main)
        try {
            manager.songPlaybackStart.hydration.hydrate(0, song, manager.playbackRequestToken)
            main.publicationQueued.await()
            block(main, lifetime.children.single())
        } finally {
            lifetime.cancel()
            main.release()
            lifetime.join()
            manager.runtimeSession.installForTest(ioScope = previousScope)
            Dispatchers.resetMain()
        }
    }

    private suspend fun withHeldExternalHydration(
        song: SongItem,
        hydrated: SongItem,
        requestSong: SongItem = song,
        inPlayback: Boolean = true,
        queue: List<SongItem> = if (inPlayback) listOf(song) else emptyList(),
        block: suspend (HeldPlaybackMainDispatcher, Job) -> Unit
    ) {
        configurePlaybackStats()
        manager.publishCurrentQueue(queue, queue.indexOf(song))
        manager.nowPlaying.publishCurrentSong(song.takeIf { inPlayback })
        val dispatcher = HeldPlaybackMainDispatcher()
        val lifetime = SupervisorJob()
        val previousScope = manager.ioScope
        manager.runtimeSession.installForTest(ioScope = CoroutineScope(lifetime + dispatcher))
        try {
            manager.hydrateSongMetadata(requestSong, hydrated)
            block(dispatcher, lifetime.children.single())
        } finally {
            lifetime.cancel()
            dispatcher.release()
            lifetime.join()
            manager.runtimeSession.installForTest(ioScope = previousScope)
        }
    }

    private fun configurePlaybackStats() {
        val stats = mock(PlaybackStatsRepository::class.java)
        `when`(stats.statsClearedAtFlow).thenReturn(MutableStateFlow(0L))
        `when`(repositories.playbackStatsRepo).thenReturn(stats)
    }

    private fun metadataRepositoryWrites(): Int = mockingDetails(repositoryField.get(null)).invocations
        .count { it.method.name == "updateSongMetadata" || it.method.name == "updateSongsMetadata" }

    @Test
    fun `unchanged app-only cover is included in a later explicit file write without replacing its baseline`() = runTest {
        val audio = temporaryFolder.newFile("retry-cover.mp3").apply { writeText("audio") }
        val selectedCover = cover("retry-selected.png")
        val reference = selectedCover.toURI().toString()
        val song = localSong(audio.path).copy(
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)
        withConfirmedCoverAbsence(true) {
            assertTrue(manager.updateSongCustomInfo(song, reference, null, null))
        }
        val edited = manager.currentPlaylist.single()
        assertEquals("", edited.originalCoverUrl)
        val coverWrites = mutableListOf<Pair<String?, Boolean>>()

        withSuccessfulAssetWrite(onWrite = { _, coverReference, writeCover, _ ->
            coverWrites += coverReference to writeCover
        }) { writes ->
            assertTrue(manager.updateSongCustomInfo(
                edited, reference, "Another title", null, writeLocalMetadata = true
            ))

            assertEquals(listOf(reference to true), coverWrites)
            assertEquals("", writes.single().originalCoverUrl)
            assertEquals("", manager.currentPlaylist.single().originalCoverUrl)
        }
    }

    @Test
    fun `repeated explicit cover restoration writes the absent original cover again`() = runTest {
        val audio = temporaryFolder.newFile("retry-cover-restore.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(
            originalName = "song", originalArtist = "artist", originalCoverUrl = "",
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)
        val coverWrites = mutableListOf<Pair<String?, Boolean>>()

        withSuccessfulAssetWrite(onWrite = { _, coverReference, writeCover, _ ->
            coverWrites += coverReference to writeCover
        }) { writes ->
            repeat(2) {
                assertTrue(manager.updateSongCustomInfo(
                    song, null, null, null, restoreBaseCover = true, writeLocalMetadata = true
                ))
            }

            assertEquals(2, writes.size)
            assertEquals(listOf(null to true, null to true), coverWrites)
            assertEquals("", manager.currentPlaylist.single().originalCoverUrl)
        }
    }

    @Test
    fun `ordinary write after reopening an app-only no-artwork restoration clears the embedded cover`() = runTest {
        val audio = temporaryFolder.newFile("reopened-empty-cover.mp3").apply { writeText("audio") }
        val selectedCover = cover("reopened-selected.png").toURI().toString()
        val song = localSong(audio.path).copy(
            originalName = "song", originalArtist = "artist", originalCoverUrl = "",
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)
        withSuccessfulAssetWrite {
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, manager.localAssets.embedLocalSongAssetsImpl(
                song, LocalSongAssetEmbedding(coverReference = selectedCover)
            ))
        }
        withRegularFileDescriptors {
            assertTrue(manager.updateSongCustomInfo(
                manager.currentPlaylist.single(), null, null, null, restoreBaseCover = true
            ))
        }
        val reopened = LocalAudioImportManager.hydrateLocalSongCoverMetadata(application, song)
        assertEquals("", reopened.originalCoverUrl)
        assertNull(reopened.customCoverUrl)
        assertNull(reopened.coverUrl)
        manager.publishCurrentQueue(listOf(reopened), 0)
        val coverWrites = mutableListOf<Pair<String?, Boolean>>()

        withSuccessfulAssetWrite(onWrite = { _, reference, writesCover, _ ->
            coverWrites += reference to writesCover
        }) { writes ->
            assertTrue(manager.updateSongCustomInfo(
                reopened, null, null, null, writeLocalMetadata = true
            ))

            assertEquals(1, writes.size)
            assertEquals(listOf(null to true), coverWrites)
            assertEquals("", manager.currentPlaylist.single().originalCoverUrl)
        }
    }

    @Test
    fun `ordinary explicit writes do not clear unknown artwork or an existing displayed base cover`() = runTest {
        val audio = temporaryFolder.newFile("unknown-or-visible-cover.mp3").apply { writeText("audio") }
        val existingCover = cover("existing-base.png").toURI().toString()
        for (song in listOf(
            localSong(audio.path),
            localSong(audio.path).copy(originalCoverUrl = "", coverUrl = existingCover)
        )) {
            manager.publishCurrentQueue(listOf(song), 0)
            val coverWrites = mutableListOf<Pair<String?, Boolean>>()
            withSuccessfulAssetWrite(onWrite = { _, reference, writesCover, _ ->
                coverWrites += reference to writesCover
            }) {
                assertTrue(manager.updateSongCustomInfo(song, null, null, null, writeLocalMetadata = true))

                assertEquals(listOf(null to false), coverWrites)
            }
        }
    }

    @Test
    fun `explicit metadata writes recover unread local lyric baselines without inventing missing tracks`() = runTest {
        val audio = temporaryFolder.newFile("write-existing-lyrics.mp3").apply { writeText("audio") }
        val originalLyric = "[00:01.00]existing local lyric"
        File(audio.parentFile, "write-existing-lyrics.lrc").writeText(originalLyric)
        val song = localSong(audio.path)
        manager.publishCurrentQueue(listOf(song), 0)

        withSuccessfulAssetWrite { writes ->
            assertTrue(manager.updateSongCustomInfo(
                song, null, "New title", null, writeLocalMetadata = true, writeLyrics = true
            ))

            assertEquals(originalLyric, writes.single().originalLyric)
            assertNull(writes.single().matchedLyric)
            assertNull(writes.single().originalTranslatedLyric)
            assertNull(writes.single().originalRomanizedLyric)
        }
    }

    @Test
    fun `local write wrapper preserves unknown physical lyric tracks without promoting them to originals`() = runTest {
        val audio = temporaryFolder.newFile("preserve-unknown-physical-lyrics.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(
            matchedLyric = "edited original", originalLyric = "first original", lyricSyncEdited = true
        )
        val inspected = LocalLyricsScanMetadata(
            lyric = "physical original", translatedLyric = "physical translation", romanizedLyric = null,
            embeddedSourceResolved = true
        )

        withCapturedPlatformWrite(inspected) { write, writes, inspectionCount ->
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, write(song))

            assertEquals(1, inspectionCount())
            assertEquals("edited original", writes.single().matchedLyric)
            assertEquals("physical translation", writes.single().matchedTranslatedLyric)
            assertEquals("", writes.single().matchedRomanizedLyric)
            assertEquals("first original", writes.single().originalLyric)
            assertNull(writes.single().originalTranslatedLyric)
            assertNull(writes.single().originalRomanizedLyric)
        }
    }

    @Test
    fun `denied local audio is neither inspected nor written during a lyric edit`() = runTest {
        val audio = temporaryFolder.newFile("denied.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(matchedLyric = "edited original", lyricSyncEdited = true)
        val lyrics = LocalLyricsScanMetadata("original", null, null, embeddedSourceResolved = true)
        denyLocalPlayback = true

        withCapturedPlatformWrite(lyrics) { write, writes, inspectionCount ->
            assertEquals(LocalMediaMetadataWriteOutcome.NOT_WRITABLE, write(song))
            assertEquals(audio.path, editSourceContext?.reference)
            assertEquals(0, inspectionCount())
            assertTrue(writes.isEmpty())
        }
    }

    @Test
    fun `local write wrapper refuses to clear unknown lyric tracks when their physical read fails`() = runTest {
        val audio = temporaryFolder.newFile("unreadable-physical-lyrics.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(matchedLyric = "edited original", lyricSyncEdited = true)

        for (inspection in listOf(null, LocalLyricsScanMetadata(null, null, null))) {
            withCapturedPlatformWrite(inspection) { write, writes, inspectionCount ->
                assertEquals(LocalMediaMetadataWriteOutcome.FAILED, write(song))

                assertEquals(1, inspectionCount())
                assertTrue(writes.isEmpty())
                assertEquals("audio", audio.readText())
            }
        }
    }

    @Test
    fun `local write wrapper does not inspect fully known lyrics or alter explicit empty tracks`() = runTest {
        val audio = temporaryFolder.newFile("known-physical-lyrics.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(
            matchedLyric = "edited original", matchedTranslatedLyric = "", originalRomanizedLyric = ""
        )

        withCapturedPlatformWrite(null) { write, writes, inspectionCount ->
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, write(song))

            assertEquals(0, inspectionCount())
            assertEquals("", writes.single().matchedTranslatedLyric)
            assertEquals("", writes.single().originalRomanizedLyric)
        }
    }

    @Test
    fun `later cover replacement preserves a no-artwork baseline loaded from metadata`() = runTest {
        val audio = temporaryFolder.newFile("song.mp3").apply { writeText("audio") }
        val editedCover = cover("edited.png")
        val newCover = cover("new.png")
        File(audio.path + ".npmeta.json").writeText(JSONObject()
            .put("originalCoverUrl", "")
            .put("coverPath", editedCover.toURI().toString())
            .toString())
        val song = localSong(audio.path).copy(
            coverUrl = editedCover.toURI().toString(),
            customCoverUrl = editedCover.toURI().toString(),
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)

        withRegularFileDescriptors {
            assertTrue(manager.updateSongCustomInfo(
                originalSong = song,
                customCoverUrl = newCover.toURI().toString(),
                customName = null,
                customArtist = null
            ))
        }

        assertEquals("", manager.currentPlaylist.single().originalCoverUrl)
        assertEquals("", JSONObject(File(audio.path + ".npmeta.json").readText()).getString("originalCoverUrl"))
    }

    @Test
    fun `first cover edit survives reopening and another edit before restoring no artwork`() = runTest {
        val audio = temporaryFolder.newFile("first-cover.mp3").apply { writeText("audio") }
        val firstCover = cover("first-selected.png", Color.BLUE)
        val secondCover = cover("second-selected.png", Color.GREEN)
        val song = localSong(audio.path).copy(
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)

        withConfirmedCoverAbsence(true) {
            assertTrue(manager.updateSongCustomInfo(song, firstCover.toURI().toString(), null, null))
            val firstBaseline = manager.currentPlaylist.single().originalCoverUrl
            val firstStored = JSONObject(File(audio.path + ".npmeta.json").readText())
            val reopened = LocalAudioImportManager.hydrateLocalSongCoverMetadata(application, song)
            manager.publishCurrentQueue(listOf(reopened), 0)
            assertTrue(manager.updateSongCustomInfo(reopened, secondCover.toURI().toString(), null, null))
            val secondBaseline = manager.currentPlaylist.single().originalCoverUrl

            assertTrue(manager.updateSongCustomInfo(
                manager.currentPlaylist.single(), null, null, null, restoreBaseCover = true
            ))

            assertEquals("", firstBaseline)
            assertEquals("", firstStored.opt("originalCoverUrl"))
            assertEquals("", reopened.originalCoverUrl)
            assertEquals("", secondBaseline)
            assertEquals("", manager.currentPlaylist.single().originalCoverUrl)
            assertNull(manager.currentPlaylist.single().customCoverUrl)
            assertNull(manager.currentPlaylist.single().coverUrl)
            assertEquals("", JSONObject(File(audio.path + ".npmeta.json").readText()).getString("originalCoverUrl"))
        }
    }

    @Test
    fun `bulk first cover edit preserves confirmed absence across reopening and restoration`() = runTest {
        val audio = temporaryFolder.newFile("first-bulk-cover.mp3").apply { writeText("audio") }
        val firstCover = cover("bulk-first-selected.png", Color.BLUE)
        val secondCover = cover("bulk-second-selected.png", Color.GREEN)
        val song = localSong(audio.path).copy(
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)
        val persistWrittenCover: (SongItem) -> Unit = { written ->
            File(audio.path + ".npmeta.json").writeText(JSONObject()
                .put("originalCoverUrl", written.originalCoverUrl ?: JSONObject.NULL)
                .put("coverPath", written.customCoverUrl)
                .toString())
        }

        withConfirmedCoverAbsence(true) {
            withSuccessfulAssetWrite(afterFirstWrite = persistWrittenCover) {
                assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, manager.localAssets.embedLocalSongAssetsImpl(
                    song, LocalSongAssetEmbedding(coverReference = firstCover.toURI().toString())
                ))
            }
            val firstBaseline = manager.currentPlaylist.single().originalCoverUrl
            val reopened = LocalAudioImportManager.hydrateLocalSongCoverMetadata(application, song)
            manager.publishCurrentQueue(listOf(reopened), 0)
            withSuccessfulAssetWrite(afterFirstWrite = persistWrittenCover) {
                assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, manager.localAssets.embedLocalSongAssetsImpl(
                    reopened, LocalSongAssetEmbedding(coverReference = secondCover.toURI().toString())
                ))
            }
            val secondBaseline = manager.currentPlaylist.single().originalCoverUrl
            assertTrue(manager.updateSongCustomInfo(
                manager.currentPlaylist.single(), null, null, null, restoreBaseCover = true
            ))

            assertEquals("", firstBaseline)
            assertEquals("", reopened.originalCoverUrl)
            assertEquals("", secondBaseline)
            assertEquals("", manager.currentPlaylist.single().originalCoverUrl)
            assertNull(manager.currentPlaylist.single().coverUrl)
            assertNull(manager.currentPlaylist.single().customCoverUrl)
        }
    }

    @Test
    fun `uncertain original artwork stays unknown for first single and bulk replacements`() = runTest {
        val audio = temporaryFolder.newFile("unknown-cover.mp3").apply { writeText("audio") }
        val selected = cover("unknown-selected.png")
        val song = localSong(audio.path).copy(
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )

        withConfirmedCoverAbsence(false) {
            manager.publishCurrentQueue(listOf(song), 0)
            withSuccessfulAssetWrite { writes ->
                assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, manager.localAssets.embedLocalSongAssetsImpl(
                    song, LocalSongAssetEmbedding(coverReference = selected.toURI().toString())
                ))
                assertNull(writes.single().originalCoverUrl)
                assertNull(manager.currentPlaylist.single().originalCoverUrl)
            }
            manager.publishCurrentQueue(listOf(song), 0)
            assertTrue(manager.updateSongCustomInfo(song, selected.toURI().toString(), null, null))
            assertNull(manager.currentPlaylist.single().originalCoverUrl)
            assertTrue(JSONObject(File(audio.path + ".npmeta.json").readText()).isNull("originalCoverUrl"))
        }
    }

    @Test
    fun `manual match preparation records only confirmed no-artwork baselines`() = runTest {
        val audio = temporaryFolder.newFile("manual-empty-cover.mp3").apply { writeText("audio") }
        val song = localSong(audio.path).copy(
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )

        for (confirmed in listOf(false, true)) {
            withConfirmedCoverAbsence(confirmed) {
                val prepared = manager.localMetadataBaseline.preserveLocalSongMetadataOriginals(song, preserveCover = true)
                assertEquals(if (confirmed) "" else null, prepared.originalCoverUrl)
            }
        }
    }

    @Test
    fun `legacy metadata lyric fallback does not become an original after reimport`() = runTest {
        val audio = temporaryFolder.newFile("legacy.mp3").apply { writeText("audio") }
        File(audio.path + ".npmeta.json").writeText(JSONObject()
            .put("matchedLyric", "edited lyric")
            .put("matchedTranslatedLyric", "edited translation")
            .put("matchedRomanizedLyric", "edited romanization")
            .toString())
        val song = LocalAudioImportManager.hydrateLocalSongTextMetadata(
            context = application,
            song = localSong(audio.path),
            resolveCoverFallback = false,
            includeEmbeddedFallback = false,
            includeEmbeddedCoverFallback = false,
            resolveDurationFallback = false
        )
        val scanned = LocalMediaSupport.inspectLyricsFast(song, includeStoredFallback = false)
        assertEquals("edited lyric", scanned.lyric)
        assertEquals("edited translation", scanned.translatedLyric)
        assertEquals("edited romanization", scanned.romanizedLyric)

        val prepared = manager.localMetadataBaseline.preserveLocalSongMetadataOriginals(song)

        assertNull(prepared.originalLyric)
        assertNull(prepared.originalTranslatedLyric)
        assertNull(prepared.originalRomanizedLyric)
    }

    @Test
    fun `real local lyric sidecar remains the original when legacy metadata contains an override`() = runTest {
        val audio = temporaryFolder.newFile("sidecar.mp3").apply { writeText("audio") }
        File(audio.path + ".npmeta.json").writeText(JSONObject()
            .put("matchedLyric", "edited metadata lyric")
            .toString())
        File(audio.parentFile, "sidecar.lrc").writeText("[00:01.00]local original lyric")

        val prepared = manager.localMetadataBaseline.preserveLocalSongMetadataOriginals(localSong(audio.path))

        assertEquals("[00:01.00]local original lyric", prepared.originalLyric)
    }

    @Test
    fun `editing a reimported legacy override keeps unresolved originals unknown`() = runTest {
        ShadowLog.clear()
        val audio = temporaryFolder.newFile("continuous.mp3").apply { writeText("audio") }
        val metadata = File(audio.path + ".npmeta.json").apply {
            writeText(JSONObject()
                .put("matchedLyric", "first edit")
                .put("matchedTranslatedLyric", "first translation")
                .put("matchedRomanizedLyric", "first romanization")
                .toString())
        }
        val song = LocalAudioImportManager.hydrateLocalSongTextMetadata(
            context = application,
            song = localSong(audio.path),
            resolveCoverFallback = false,
            includeEmbeddedFallback = false,
            includeEmbeddedCoverFallback = false,
            resolveDurationFallback = false
        )
        manager.publishCurrentQueue(listOf(song), 0)
        val previousIoScope = manager.ioScope
        manager.runtimeSession.installForTest(ioScope = backgroundScope)
        try {
            val applied = withRegularFileDescriptors {
                manager.lyricPersistence.updateSongLyricsAndTranslationImpl(
                    songToUpdate = song,
                    newLyrics = "second edit",
                    newTranslatedLyrics = "second translation",
                    newRomanizedLyrics = "second romanization"
                )
            }
            assertTrue(ShadowLog.getLogs().joinToString("\n") { "${it.tag}: ${it.msg}" }, applied)

            val updated = manager.currentPlaylist.single()
            assertNull(updated.originalLyric)
            assertNull(updated.originalTranslatedLyric)
            assertNull(updated.originalRomanizedLyric)
            val stored = JSONObject(metadata.readText())
            assertTrue(stored.isNull("originalLyric"))
            assertTrue(stored.isNull("originalTranslatedLyric"))
            assertTrue(stored.isNull("originalRomanizedLyric"))
        } finally {
            manager.runtimeSession.installForTest(ioScope = previousIoScope)
        }
    }

    @Test
    fun `bulk embedding does not capture unresolved legacy metadata overrides`() = runTest {
        val audio = temporaryFolder.newFile("bulk-legacy.mp3").apply { writeText("audio") }
        File(audio.path + ".npmeta.json").writeText(JSONObject()
            .put("matchedLyric", "legacy edit")
            .put("matchedTranslatedLyric", "legacy translation")
            .put("matchedRomanizedLyric", "legacy romanization")
            .toString())
        val song = localSong(audio.path).copy(
            matchedLyric = "legacy edit", matchedTranslatedLyric = "legacy translation",
            matchedRomanizedLyric = "legacy romanization"
        )
        manager.publishCurrentQueue(listOf(song), 0)

        withSuccessfulAssetWrite { writes ->
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS,
                manager.localAssets.embedLocalSongAssetsImpl(song, replacementLyrics()))

            for (updated in listOf(writes.first(), manager.currentPlaylist.single())) {
                assertNull(updated.originalLyric)
                assertNull(updated.originalTranslatedLyric)
                assertNull(updated.originalRomanizedLyric)
            }
        }
    }

    @Test
    fun `bulk embedding captures real sidecar lyrics before the write replaces them`() = runTest {
        val audio = temporaryFolder.newFile("bulk-sidecar.mp3").apply { writeText("audio") }
        val lyric = File(audio.parentFile, "bulk-sidecar.lrc").apply {
            writeText("[00:01.00]original local lyric")
        }
        val song = localSong(audio.path).copy(matchedLyric = "cached edit")
        manager.publishCurrentQueue(listOf(song), 0)

        withSuccessfulAssetWrite(afterFirstWrite = { lyric.writeText("replacement lyric") }) { writes ->
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS,
                manager.localAssets.embedLocalSongAssetsImpl(song, replacementLyrics()))

            assertEquals("[00:01.00]original local lyric", writes.first().originalLyric)
            assertEquals("[00:01.00]original local lyric", manager.currentPlaylist.single().originalLyric)
        }
    }

    @Test
    fun `bulk embedding preserves known empty and nonempty original lyric baselines`() = runTest {
        for ((index, original) in listOf("", "known original").withIndex()) {
            val audio = temporaryFolder.newFile("bulk-known-$index.mp3").apply { writeText("audio") }
            val song = localSong(audio.path).copy(
                matchedLyric = "previous edit", matchedTranslatedLyric = "previous translation",
                matchedRomanizedLyric = "previous romanization", originalLyric = original,
                originalTranslatedLyric = original, originalRomanizedLyric = original
            )
            manager.publishCurrentQueue(listOf(song), 0)

            withSuccessfulAssetWrite { writes ->
                assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS,
                    manager.localAssets.embedLocalSongAssetsImpl(song, replacementLyrics()))

                for (updated in listOf(writes.first(), manager.currentPlaylist.single())) {
                    assertEquals(original, updated.originalLyric)
                    assertEquals(original, updated.originalTranslatedLyric)
                    assertEquals(original, updated.originalRomanizedLyric)
                }
            }
        }
    }

    @Test
    fun `bulk embedding keeps original baselines determined concurrently with its write`() = runTest {
        val audio = temporaryFolder.newFile("bulk-concurrent.mp3").apply { writeText("audio") }
        File(audio.parentFile, "bulk-concurrent.lrc").writeText("[00:01.00]initial source")
        val song = localSong(audio.path)
        manager.publishCurrentQueue(listOf(song), 0)

        withSuccessfulAssetWrite(afterFirstWrite = {
            manager.publishCurrentQueue(listOf(song.copy(
                originalLyric = "newer original", originalTranslatedLyric = "newer translation",
                originalRomanizedLyric = "newer romanization"
            )), 0)
        }) { writes ->
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS,
                manager.localAssets.embedLocalSongAssetsImpl(song, replacementLyrics()))

            assertEquals(2, writes.size)
            val updated = manager.currentPlaylist.single()
            assertEquals("newer original", updated.originalLyric)
            assertEquals("newer translation", updated.originalTranslatedLyric)
            assertEquals("newer romanization", updated.originalRomanizedLyric)
        }
    }

    @Test
    fun `bulk cover embedding preserves a no-artwork baseline stored in metadata`() = runTest {
        val audio = temporaryFolder.newFile("bulk-empty-cover.mp3").apply { writeText("audio") }
        val editedCover = cover("bulk-edited.png", Color.BLUE)
        val newCover = cover("bulk-new.png", Color.GREEN)
        File(audio.path + ".npmeta.json").writeText(JSONObject()
            .put("originalCoverUrl", "")
            .put("coverPath", editedCover.toURI().toString())
            .toString())
        val song = localSong(audio.path).copy(
            coverUrl = editedCover.toURI().toString(), customCoverUrl = editedCover.toURI().toString(),
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)

        withSuccessfulAssetWrite { writes ->
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, manager.localAssets.embedLocalSongAssetsImpl(
                song, LocalSongAssetEmbedding(coverReference = newCover.toURI().toString())
            ))

            assertEquals("", writes.first().originalCoverUrl)
            assertEquals("", manager.currentPlaylist.single().originalCoverUrl)
        }
    }

    @Test
    fun `bulk cover embedding retains an existing original instead of backing up the edited cover`() = runTest {
        val audio = temporaryFolder.newFile("bulk-known-cover.mp3").apply { writeText("audio") }
        val originalCover = cover("bulk-original.png", Color.RED)
        val editedCover = cover("bulk-current.png", Color.BLUE)
        val newCover = cover("bulk-replacement.png", Color.GREEN)
        File(audio.path + ".npmeta.json").writeText(JSONObject()
            .put("coverPath", editedCover.toURI().toString()).toString())
        val song = localSong(audio.path).copy(
            coverUrl = editedCover.toURI().toString(), customCoverUrl = editedCover.toURI().toString(),
            originalCoverUrl = originalCover.toURI().toString(),
            originalLyric = "", originalTranslatedLyric = "", originalRomanizedLyric = ""
        )
        manager.publishCurrentQueue(listOf(song), 0)

        withSuccessfulAssetWrite {
            assertEquals(LocalMediaMetadataWriteOutcome.SUCCESS, manager.localAssets.embedLocalSongAssetsImpl(
                song, LocalSongAssetEmbedding(coverReference = newCover.toURI().toString())
            ))

            val restored = File(URI(requireNotNull(manager.currentPlaylist.single().originalCoverUrl)))
            assertArrayEquals(originalCover.readBytes(), restored.readBytes())
        }
    }

    @Test
    fun `revoked lyric read permission leaves best effort metadata preparation available`() = runTest {
        lyricProbeFailure = SecurityException("local permission revoked")
        val song = localSong("content://unavailable.local/audio/7")

        val prepared = manager.localMetadataBaseline.preserveLocalSongMetadataOriginals(song)

        assertTrue(lyricProbeCount > 0)
        assertEquals(song, prepared)
    }

    @Test
    fun `cancellation during local lyric inspection is propagated`() = runTest {
        val cancelled = CancellationException("cancelled local inspection")
        lyricProbeFailure = cancelled

        val failure = runCatching {
            manager.localMetadataBaseline.preserveLocalSongMetadataOriginals(localSong("content://unavailable.local/audio/8"))
        }.exceptionOrNull()

        assertTrue(lyricProbeCount > 0)
        assertTrue(failure is CancellationException)
        assertEquals(cancelled.message, failure?.message)
        assertTrue(generateSequence(failure) { it.cause }.any { it === cancelled })
    }

    private fun localSong(reference: String) = SongItem(
        7L, "song", "artist", "__local_files__", 0L, 1000L, null,
        mediaUri = reference,
        localFilePath = reference.takeIf { it.startsWith('/') },
        localFileName = "song.mp3"
    )

    private fun replacementLyrics() = LocalSongAssetEmbedding(
        lyrics = "replacement lyric", translatedLyrics = "replacement translation",
        romanizedLyrics = "replacement romanization"
    )

    private suspend fun withConfirmedCoverAbsence(confirmed: Boolean, block: suspend () -> Unit) =
        withRegularFileDescriptors {
            mockStatic(LocalCoverBaselineInspector::class.java, Answer { invocation ->
                if (invocation.method.name == "hasConfirmedNoOriginalCover") confirmed
                else invocation.callRealMethod()
            }).use { block() }
        }

    private suspend fun <T> withRegularFileDescriptors(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        // Robolectric 的 fstat 丢失路径，按真实打开文件补回类型和身份
        val files = IdentityHashMap<FileDescriptor, File>()
        mockStatic(ParcelFileDescriptor::class.java, CALLS_REAL_METHODS).use { descriptors ->
            descriptors.`when`<ParcelFileDescriptor> {
                ParcelFileDescriptor.open(any(File::class.java), anyInt())
            }.thenAnswer { invocation ->
                (invocation.callRealMethod() as ParcelFileDescriptor).also { descriptor ->
                    files[descriptor.fileDescriptor] = invocation.getArgument(0)
                }
            }
            mockStatic(Os::class.java, CALLS_REAL_METHODS).use { os ->
                os.`when`<StructStat> { Os.fstat(any()) }.thenAnswer { invocation ->
                    // 只补本测试打开的文件, 别的 fd(并行测试打开的)用真实实现,
                    // 否则会拿错文件的状态, 报"伴随文件不支持稳定普通文件身份"
                    val descriptor = invocation.getArgument<FileDescriptor>(0)
                    val file = files[descriptor] ?: return@thenAnswer invocation.callRealMethod()
                    Os.stat(file.absolutePath)
                }
                block()
            }
        }
    }

    private suspend fun withSuccessfulAssetWrite(
        afterFirstWrite: ((SongItem) -> Unit)? = null,
        onWrite: ((SongItem, String?, Boolean, Boolean) -> Unit)? = null,
        block: suspend (List<SongItem>) -> Unit
    ) = withContext(Dispatchers.IO) {
        val writes = mutableListOf<SongItem>()
        val previousWrite = manager.localAssets.replaceWriteForTest { target, cover, writeCover, writeLyrics, _ ->
            writes += target
            onWrite?.invoke(target, cover, writeCover, writeLyrics)
            if (writes.size == 1) afterFirstWrite?.invoke(target)
            LocalMediaMetadataWriteOutcome.SUCCESS
        }
        try {
            block(writes)
        } finally {
            manager.localAssets.replaceWriteForTest(previousWrite)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun withCapturedPlatformWrite(
        inspection: LocalLyricsScanMetadata?,
        block: suspend (suspend (SongItem) -> LocalMediaMetadataWriteOutcome, List<SongItem>, () -> Int) -> Unit
    ) {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            withContext(Dispatchers.IO) {
                val writes = mutableListOf<SongItem>()
                var inspectionCount = 0
                val write: suspend (SongItem) -> LocalMediaMetadataWriteOutcome = { song ->
                    manager.localAssets.writeLocalEditableMetadata(
                        song = song,
                        writeCover = false,
                        writeLyrics = true,
                        inspectEmbeddedLyrics = { _, _ ->
                            inspectionCount++
                            inspection
                        },
                        writeMetadata = { _, target, _, _, _ ->
                            writes += target
                            LocalMediaMetadataWriteOutcome.SUCCESS
                        }
                    )
                }
                block(write, writes) { inspectionCount }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun cover(name: String, color: Int = Color.BLACK): File = temporaryFolder.newFile(name).also { file ->
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }
}
