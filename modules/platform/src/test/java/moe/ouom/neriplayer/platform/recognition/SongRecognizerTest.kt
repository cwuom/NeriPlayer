package moe.ouom.neriplayer.platform.recognition

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchConfidence
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import moe.ouom.neriplayer.platform.recognition.search.FoundVersions
import moe.ouom.neriplayer.platform.recognition.search.RecognizedSongFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SongRecognizerTest {
    private val clip = RecognitionClip(FloatArray(10), 8_000)
    private val searched = mutableListOf<String>()

    @Test
    fun `songs of the platform itself are used without searching`() = runBlocking {
        val outcome = recognizer(source("netease", track("晴空", 80, song(1L)), track("晴空 (Live)", 90, song(2L))))
            .recognize(clip)

        assertEquals(listOf(2L, 1L), outcome.songs.map { it.song.id })
        assertEquals(ImportMatchConfidence.HIGH, outcome.songs.first().level)
        assertEquals(ImportMatchConfidence.MEDIUM, outcome.songs.last().level)
        assertEquals(setOf("netease"), outcome.songs.first().recognizedBy)
        assertTrue(searched.isEmpty())
    }

    @Test
    fun `other services are searched and the match lowers their confidence`() = runBlocking {
        val outcome = recognizer(source("other", track("晴空", 90))) {
            listOf(found(5L, 95), found(6L, 50, ImportMatchSource.BILIBILI))
        }.recognize(clip)

        assertEquals(listOf("晴空"), searched)
        assertEquals(listOf(5L, 6L), outcome.songs.map { it.song.id })
        assertEquals(listOf(86, 45), outcome.songs.map { it.confidence })
        assertEquals(ImportMatchSource.BILIBILI, outcome.songs.last().platform)
        assertEquals(ImportMatchConfidence.LOW, outcome.songs.last().level)
    }

    @Test
    fun `services that agree raise the confidence and are listed once`() = runBlocking {
        val outcome = recognizer(
            source("netease", track("晴空", 70, song(1L)), track("别的歌", 75, song(3L))),
            source("other", track("晴空 (2020 Remaster)", 80))
        ) { listOf(found(1L, 100)) }.recognize(clip)

        assertEquals(listOf(1L, 3L), outcome.songs.map { it.song.id })
        assertEquals(94, outcome.songs.first().confidence)
        assertEquals(setOf("netease", "other"), outcome.songs.first().recognizedBy)
        assertEquals(75, outcome.songs.last().confidence)
    }

    @Test
    fun `the same title by someone else is not agreement`() = runBlocking {
        val outcome = recognizer(
            source("netease", track("晴空", 70, song(1L))),
            source("other", track("晴空", 80, artist = "另一个人"))
        ) { listOf(found(9L, 100)) }.recognize(clip)

        assertEquals(listOf(80, 70), outcome.songs.map { it.confidence })
    }

    @Test
    fun `confidence never reaches certainty`() = runBlocking {
        val outcome = recognizer(
            source("netease", track("晴空", 98, song(1L))),
            source("other", track("晴空", 98))
        ) { listOf(found(1L, 100)) }.recognize(clip)

        assertEquals(99, outcome.songs.single().confidence)
    }

    @Test
    fun `a service without an answer does not hide the others`() = runBlocking {
        val outcome = recognizer(
            failing("down", IOException("offline")),
            source("netease", track("晴空", 80, song(1L)))
        ).recognize(clip)

        assertEquals(listOf(1L), outcome.songs.map { it.song.id })
        assertEquals("外面要知道这次不完整", RecognitionFailure.UNAVAILABLE, outcome.failure)
    }

    @Test
    fun `songs found before a service got too busy are kept`() = runBlocking {
        val busy = RecognitionBusyException(IOException("limited"), listOf(track("晴空", 80, song(1L))))
        val outcome = recognizer(failing("down", IOException("offline")), failing("netease", busy)).recognize(clip)

        assertEquals(listOf(1L), outcome.songs.map { it.song.id })
        assertEquals("限流最要紧，不能被断网盖住", RecognitionFailure.BUSY, outcome.failure)
    }

    @Test
    fun `agreement does not turn a poor match into the right version`() = runBlocking {
        val outcome = recognizer(source("a", track("晴空", 90)), source("b", track("晴空", 90))) {
            listOf(found(6L, 50))
        }.recognize(clip)

        assertEquals(50, outcome.songs.single().confidence)
    }

    @Test
    fun `a search without an answer is not the same as no playable version`() = runBlocking {
        val offline = recognizer(source("other", track("晴空", 90))) { throw IOException("offline") }.recognize(clip)
        assertEquals(RecognitionOutcome(failure = RecognitionFailure.UNAVAILABLE), offline)

        val limited = recognizer(source("other", track("晴空", 90))) {
            throw RecognitionBusyException(IOException("limited"))
        }.recognize(clip)
        assertEquals(RecognitionOutcome(failure = RecognitionFailure.BUSY), limited)
    }

    @Test
    fun `no answer at all is reported instead of no match`() = runBlocking {
        assertEquals(
            RecognitionFailure.UNAVAILABLE,
            recognizer(failing("a", IOException("offline"))).recognize(clip).failure
        )
        assertEquals(
            RecognitionFailure.BUSY,
            recognizer(source("quiet"), failing("b", RecognitionBusyException(IOException("limited"))))
                .recognize(clip).failure
        )
        assertEquals(RecognitionOutcome(), recognizer(source("quiet")).recognize(clip))
    }

    @Test
    fun `a song without a playable version is still named`() = runBlocking {
        val outcome = recognizer(source("other", track("冷门歌", 90), track("冷门歌", 80))).recognize(clip)

        assertTrue(outcome.songs.isEmpty())
        assertEquals(listOf("冷门歌"), outcome.unplayable.map { it.title })
        assertNull(outcome.failure)
    }

    @Test
    fun `the surest of the songs without a playable version comes first`() = runBlocking {
        val outcome = recognizer(source("a", track("听错的歌", 55)), source("b", track("冷门歌", 95))).recognize(clip)
        assertEquals(listOf("冷门歌", "听错的歌"), outcome.unplayable.map { it.title })
    }

    @Test
    fun `a service that hangs does not hold back what the others found`() = runTest {
        val outcome = recognizer(answering("slow") { awaitCancellation() }, source("netease", track("晴空", 80, song(1L)))).recognize(clip)
        assertEquals(listOf(1L), outcome.songs.map { it.song.id })
        assertEquals(RecognitionFailure.UNAVAILABLE, outcome.failure)
        assertTrue("${testScheduler.currentTime} ms", testScheduler.currentTime <= 15_000)

        // 对方自己设的超时也只算它一家没答复
        val impatient = answering("impatient") { withTimeout(100) { awaitCancellation() } }
        assertEquals(1, recognizer(impatient, source("netease", track("晴空", 80, song(1L)))).recognize(clip).songs.size)
    }

    @Test
    fun `a search that hangs keeps the songs that need no search`() = runTest {
        val outcome = recognizer(source("netease", track("晴空", 80, song(1L))), source("other", track("别的歌", 90))) {
            awaitCancellation()
        }.recognize(clip)
        assertEquals(listOf(1L), outcome.songs.map { it.song.id })
    }

    @Test
    fun `a limited search is reported together with what the other platform found`() = runBlocking {
        val outcome = SongRecognizer(listOf(source("other", track("晴空", 60)))) {
            FoundVersions(listOf(found(5L, 90, ImportMatchSource.BILIBILI)), limited = true)
        }.recognize(clip)
        assertEquals(listOf(5L), outcome.songs.map { it.song.id })
        assertEquals("外面知道了才不会接着问", RecognitionFailure.BUSY, outcome.failure)
    }

    @Test
    fun `stopping is passed on`() = runTest {
        var result: Result<RecognitionOutcome>? = null
        val asking = launch { result = runCatching { recognizer(answering("a") { awaitCancellation() }).recognize(clip) } }
        runCurrent()
        asking.cancelAndJoin()
        assertTrue("$result", result?.exceptionOrNull() is CancellationException)
    }

    private fun recognizer(
        vararg sources: SongRecognitionSource,
        find: suspend (RecognizedTrack) -> List<ImportMatchCandidate> = { emptyList() }
    ) = SongRecognizer(sources.toList(), RecognizedSongFinder { track ->
        synchronized(searched) { searched += track.title }
        FoundVersions(find(track))
    })

    private fun source(name: String, vararg tracks: RecognizedTrack) = object : SongRecognitionSource {
        override val id = name
        override suspend fun recognize(clip: RecognitionClip) = tracks.toList()
    }

    private fun failing(name: String, error: Exception) = answering(name) { throw error }

    private fun answering(name: String, answer: suspend () -> List<RecognizedTrack>) = object : SongRecognitionSource {
        override val id = name
        override suspend fun recognize(clip: RecognitionClip): List<RecognizedTrack> = answer()
    }

    private fun track(title: String, confidence: Int, neteaseSong: SongItem? = null, artist: String = "歌手") =
        RecognizedTrack(title, artist, confidence = confidence, neteaseSong = neteaseSong)

    private fun found(id: Long, score: Int, source: ImportMatchSource = ImportMatchSource.NETEASE) =
        ImportMatchCandidate(song(id), source, score, PlaylistImportReading("晴空", "歌手"))

    private fun song(id: Long) = SongItem(
        id = id,
        name = "晴空",
        artist = "歌手",
        album = "专辑",
        albumId = 0L,
        durationMs = 200_000L,
        coverUrl = null
    )
}
