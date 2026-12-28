package moe.ouom.neriplayer.core.player.download.source

import moe.ouom.neriplayer.core.player.download.DownloadExecutionAttemptState
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import android.content.Context
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.core.player.download.lyrics.AudioDownloadLyricsCoordinator
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicDownloadSource
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import moe.ouom.neriplayer.core.download.WorkingResumeFingerprint
import moe.ouom.neriplayer.core.download.execution.DownloadExecutionHostTestSupport
import moe.ouom.neriplayer.core.download.execution.host.DownloadTransferAdmissionDeferredException
import moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadAttemptFailure
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadAttemptPreparation
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadAttempts
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadSongExecution

class AudioDownloadServerIntegrationTest {
    private var previousHosts: DownloadHostBindings? = null
    private val sources = mock(DownloadSourceServices::class.java)
    private val repository = mock(SubsonicRepository::class.java)
    private val ref = ServerSongRef("00000000-0000-0000-0000-000000000001", "song:中文/1")
    private val song = SongItem(ref.numericId, "Song", "Artist", "Album", 0L, 60_000L, null,
        channelId = ServerSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri)

    @Before
    fun installHosts() {
        `when`(sources.subsonicRepository).thenReturn(repository)
        previousHosts = DownloadHosts.replaceForTest(DownloadHostBindings(
            mock(DownloadEnvironment::class.java), sources, mock(DownloadLyricServices::class.java),
            mock(DownloadCredentials::class.java), mock(DownloadedPlaybackHost::class.java)))
    }

    @After
    fun restoreHosts() { DownloadHosts.replaceForTest(previousHosts) }

    @Test
    fun `a cache hit keeps the playable reference and a fresh request reaches a pausable source lookup`() = runBlocking<Unit> {
        val context = object : DownloadExecutionHostTestSupport() {}.mockContext()
        `when`(DownloadHosts.environment.applicationContext).thenReturn(context)
        `when`(context.getString(R.string.download_file_exists, song.name)).thenReturn("Cached")
        val key = song.stableKey()
        val operation = "server-refresh"
        val cached = StoredEntry("song.aac", "/song.aac", "file:///song.aac", "/song.aac", 9L, 1L)
        val playback = mock(AudioDownloadPlaybackCoordinator::class.java)
        `when`(playback.findFastCachedManagedDownloadForStart(context, song)).thenReturn(cached)
        val execution = with(AudioDownloadManager) {
            AudioDownloadSongExecution(
                cancellation, references, failure, attempts, operationRegistry, progressStore, lazyOf(playback)
            )
        }
        val tasks = GlobalDownloadManager.taskStore
        val attempt = checkNotNull(tasks.prepareDownloadTask(song))
        val registry = AudioDownloadManager.operationRegistry
        val bridge = AudioDownloadManager.completedAudioReferenceRegistry
        val quality = DownloadAudioQualitySelection("lossless", "high", "hires")
        try {
            bridge.rememberCompletedAudioReference(song, cached)
            val hit = execution.executeDownloadSong(context, song, null, attempt, operation, quality, false)
            assertEquals(cached, hit)
            assertEquals(cached, bridge.peekCompletedAudioReference(key))
            verify(repository, never()).download(song)

            registry.markCoreCommitted(operation)
            val deferred = DownloadTransferAdmissionDeferredException(operation, attempt)
            var paused = false
            doAnswer {
                paused = AudioDownloadManager.cancellation.pauseOperationDownloadForExecutionHost(operation)
                throw deferred
            }.`when`(repository).download(song)

            val error = runCatching {
                execution.executeDownloadSong(context, song, null, attempt, operation, quality, true)
            }.exceptionOrNull()

            verify(repository).download(song)
            assertEquals(deferred, error)
            assertTrue(paused)
        } finally {
            registry.clearCoreCommitted(operation)
            bridge.clearCompletedAudioReference(key)
            tasks.removeDownloadTask(key, attempt)
        }
    }

    @Test
    fun `a missing source on an offline network leaves the next lookup to durable retry`() = runBlocking<Unit> {
        val context = mock(Context::class.java)
        `when`(context.getString(R.string.download_no_url, song.name)).thenReturn("No source")
        var lookups = 0
        val resolver = mock(AudioDownloadAttemptPreparation::class.java) {
            if (++lookups > 1) throw AssertionError("unexpected immediate source retry")
            null
        }
        val quality = DownloadAudioQualitySelection("lossless", "high", "hires")
        val state = DownloadExecutionAttemptState(activeWorkingFileName = "song.aac")
        val localCancellation = mock(AudioDownloadCancellation::class.java)
        val publisher = mock(AudioDownloadProgressPublisher::class.java)
        val registry = AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership())
        val progress = AudioDownloadProgressStore(bufferCapacity = 2)
        val localReferences = mock(AudioDownloadReferences::class.java)
        val attempts = with(AudioDownloadManager) {
            AudioDownloadAttempts(
                cancellation = localCancellation,
                progressPublisher = publisher,
                references = localReferences,
                preparation = resolver,
                failure = AudioDownloadAttemptFailure(
                    localCancellation, publisher, retrySignal, localReferences, httpClient, registry, progress, hlsResumeStore
                ),
                transferCycle = transferCycle,
                payloadTransfer = payloadTransfer,
                coreCommit = coreCommit,
                operationRegistry = registry,
                progressStore = progress,
                transferWatchdog = transferWatchdog,
                coreCommitSemaphore = coreCommitSemaphore
            )
        }

        val error = runCatching {
            attempts.runDownloadAttempts(context, song, null, null, "", quality, false, false, state)
        }.exceptionOrNull()

        assertTrue(error is RetryableDownloadFailureException)
        assertTrue((error as RetryableDownloadFailureException).networkUnavailable)
        assertEquals("DOWNLOAD_SOURCE_MISSING", error.errorCode)
        assertEquals(1, lookups)
        verify(resolver).resolveDownloadSourceForAttempt(song, quality, false, false, state)
    }

    @Test
    fun `server resolver forwards raw metadata and never falls through to another platform`() = runBlocking<Unit> {
        `when`(repository.download(song)).thenReturn(SubsonicDownloadSource(
            ref.resourceUrl("download"), "audio/aac", "aac", 4096L, 60_000L))

        val result = AudioDownloadManager.preparation.resolveDownloadSourceForAttempt(song,
            DownloadAudioQualitySelection("lossless", "high", "hires"), false, false,
            DownloadExecutionAttemptState())

        assertEquals(ref.resourceUrl("download"), result?.url)
        assertEquals("audio/aac", result?.mimeType)
        assertEquals("aac", result?.fileExtensionHint)
        assertEquals(4096L, result?.contentLength)
        assertEquals(60_000L, result?.durationMs)
        verify(sources, never()).neteaseClient
        verify(sources, never()).biliClient
        verify(sources, never()).youtubeMusicPlaybackRepository
    }

    @Test
    fun `server auth refusal stays typed and never becomes a netease request`() = runBlocking<Unit> {
        val error = SubsonicException.http(401, null)
        doAnswer { throw error }.`when`(repository).download(song)
        val received = runCatching {
            AudioDownloadManager.preparation.resolveDownloadSourceForAttempt(song,
                DownloadAudioQualitySelection("lossless", "high", "hires"), false, false,
                DownloadExecutionAttemptState())
        }.exceptionOrNull()

        assertEquals(error, received)
        verify(sources, never()).neteaseClient
    }

    @Test
    fun `server lyrics become standalone sidecars without querying netease`() = runBlocking<Unit> {
        `when`(repository.lyrics(song)).thenReturn(listOf(LyricEntry("server line", 1230L, 5000L)))

        val result = downloadLyrics(song)

        assertEquals("[00:01.23]server line", result.lyricContent)
        assertTrue(result.expectedLyric)
        assertFalse(result.expectedTranslatedLyric)
        assertNull(result.translatedLyricContent)
        verify(repository).lyrics(song)
        verify(sources, never()).neteaseClient
    }

    @Test
    fun `explicit server lyric clear avoids remote lyrics and retains translated and romanized edits`() = runBlocking<Unit> {
        val edited = song.copy(matchedLyric = "", matchedTranslatedLyric = "[00:01.00]translation",
            matchedRomanizedLyric = "[00:01.00]romanized", lyricSyncEdited = true)

        val result = downloadLyrics(edited)

        assertNull(result.lyricContent)
        assertFalse(result.expectedLyric)
        assertEquals(edited.matchedTranslatedLyric, result.translatedLyricContent)
        assertEquals(edited.matchedRomanizedLyric, result.romanizedLyricContent)
        verify(repository, never()).lyrics(edited)
    }

    @Test
    fun `temporary server lyric failure reaches post core recovery instead of becoming no lyrics`() = runBlocking<Unit> {
        val failure = SubsonicException.http(503, "1")
        doAnswer { throw failure }.`when`(repository).lyrics(song)

        assertEquals(failure, runCatching { downloadLyrics(song) }.exceptionOrNull())
    }

    @Test
    fun `persisted resume uses only the reversible server reference and opaque resource URL`() {
        val raw = ManagedDownloadStorageJsonCodec.workingResumeMetadataToJson(song,
            moe.ouom.neriplayer.core.download.WorkingResumeFingerprint(
                sourceUrl = ref.resourceUrl("download"), etag = "\"raw-version\"", expectedContentLength = 4096L),
            operationId = "server-operation").toString()
        val restored = ManagedDownloadStorageJsonCodec.workingResumeMetadataSongFromJson(raw)

        assertEquals(song.stableKey(), restored?.stableKey())
        assertEquals(ref, restored?.let(ServerSongRef::from))
        assertFalse(raw.contains("password", ignoreCase = true))
        assertFalse(raw.contains("Authorization", ignoreCase = true))
        assertFalse(raw.contains("?"))
        assertEquals(ref.resourceUrl("download"),
            ManagedDownloadStorageJsonCodec.workingResumeFingerprintFromJson(raw)?.sourceUrl)
    }

    private suspend fun downloadLyrics(input: SongItem): DownloadedSidecarReferences {
        val context = mock(Context::class.java)
        `when`(context.getString(R.string.download_lyrics_matched, input.name)).thenReturn("matched")
        return AudioDownloadLyricsCoordinator.download(context, input, input.stableKey(), "server",
            ensureNotCancelled = { _, _, _, _, _, _ -> },
            writeSidecar = { _, stage, _, _, _, _, _ -> "/lyrics/$stage.lrc" },
            rememberPartial = { _, _, _ -> })
    }
}
