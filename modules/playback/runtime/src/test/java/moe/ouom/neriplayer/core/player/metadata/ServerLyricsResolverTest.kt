package moe.ouom.neriplayer.core.player.metadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServerLyricsResolverTest {
    private val ref = ServerSongRef("00000000-0000-0000-0000-000000000001", "track")
    private val song = SongItem(ref.numericId, "Song", "Artist", "Album", 0, 180_000, null,
        channelId = ServerSongRef.CHANNEL, audioId = ref.audioId, mediaUri = ref.mediaUri)

    private fun match(title: String = "Song", artist: String = "Artist", durationMs: Long = 180_000,
                      confidence: EditableLyricMatchConfidence = EditableLyricMatchConfidence.HIGH,
                      fit: EditableLyricTimelineFit = EditableLyricTimelineFit.FITS) = RankedEditableLyricMatch(
        candidate = EditableLyricMatchCandidate("123", EditableLyricMatchSource.CLOUD_MUSIC,
            title, artist, "Album", durationMs, "[00:01.00]First\n[00:03.00]Second",
            translatedLyrics = "[00:01.00]第一行\n[00:03.00]第二行"),
        score = 100, durationDeltaMs = kotlin.math.abs(durationMs - song.durationMs), confidence = confidence,
        timelineFit = fit
    )

    @Test fun `server lyrics take precedence and never call the online matcher`() = runTest {
        val original = listOf(LyricEntry("server", 0, 1000))
        val resolved = ServerLyricsResolver().resolve(song, true, 0, 0,
            catalogLyrics = { ServerLyricsResult(original) }, matchLyrics = { error("must not match") })
        assertEquals(original, resolved.lyrics)
        assertFalse(resolved.matchedOnline)
        assertTrue(resolved.translatedLyrics.isEmpty())
    }

    @Test fun `missing lyrics reuse matcher metadata sources and one candidate for all tracks`() = runTest {
        var requested: EditableLyricMatchRequest? = null
        val resolved = ServerLyricsResolver().resolve(song, false, 0, 0, catalogLyrics = { catalog() },
            matchLyrics = { requested = it; listOf(match()) })
        assertEquals("Song", requested?.trackName)
        assertEquals("Artist", requested?.artistName)
        assertEquals("Album", requested?.albumName)
        assertEquals(180_000L, requested?.durationMs)
        assertEquals(false, requested?.preferWordTimed)
        assertEquals(setOf(EditableLyricMatchSource.CLOUD_MUSIC, EditableLyricMatchSource.QQ_MUSIC,
            EditableLyricMatchSource.KUGOU, EditableLyricMatchSource.LRCLIB), requested?.sources)
        assertEquals(listOf("First", "Second"), resolved.lyrics.map { it.text })
        assertEquals(listOf("第一行", "第二行"), resolved.translatedLyrics.map { it.text })
        assertEquals(123L, resolved.neteaseSongId)
        assertTrue(resolved.matchedOnline)
    }

    @Test fun `mismatched title artist duration confidence and overflowing timelines are rejected`() = runTest {
        val rejected = listOf(match(title = "Unrelated"), match(artist = "Someone Else"),
            match(durationMs = 900_000), match(confidence = EditableLyricMatchConfidence.LOW),
            match(confidence = EditableLyricMatchConfidence.MEDIUM), match(fit = EditableLyricTimelineFit.OVERFLOWS))
        for (candidate in rejected) {
            val resolved = ServerLyricsResolver().resolve(song, true, 0, 0,
                catalogLyrics = { catalog() }, matchLyrics = { listOf(candidate) })
            assertTrue(candidate.toString(), resolved.lyrics.isEmpty())
        }
    }

    @Test fun `server failure can recover online but remains retryable when no match exists`() = runTest {
        val error = java.io.IOException("server failed")
        val recovered = ServerLyricsResolver().resolve(song, true, 0, 0,
            catalogLyrics = { throw error }, matchLyrics = { listOf(match()) })
        assertTrue(recovered.matchedOnline)
        try {
            ServerLyricsResolver().resolve(song, true, 0, 0,
                catalogLyrics = { throw error }, matchLyrics = { emptyList() })
            fail("server failure was hidden")
        } catch (actual: java.io.IOException) { assertSame(error, actual) }
    }

    @Test fun `primary lookups never reuse a miss while companion lookups do`() = runTest {
        var matches = 0
        val resolver = ServerLyricsResolver()
        val failed = LyricLoadFailure.attempt { resolver.resolve(song, true, 0, 0, { catalog() }, { throw java.io.IOException() }) }
        assertTrue(failed.result.lyrics.isEmpty() && failed.hasFailed)
        // 生产匹配器把来源异常吞成空列表，这里的未命中可能只是暂时失败
        assertTrue(resolver.resolve(song, true, 0, 0, { catalog() }, { matches++; emptyList() }).lyrics.isEmpty())
        val companion = resolver.resolve(song, true, 0, 0, { error("companion must reuse") },
            { error("companion must reuse") }, reuseExpiredEntry = true)
        assertTrue(companion.lyrics.isEmpty())
        assertNull(resolver.peekMatchedSource(song, true, 0, 0))
        val recovered = resolver.resolve(song, true, 0, 0, { catalog() }, { matches++; listOf(match()) })
        assertTrue(recovered.matchedOnline)
        assertEquals(2, matches)
        assertEquals(recovered, resolver.resolve(song, true, 0, 0, { error("cached") }, { error("cached") },
            reuseExpiredEntry = true))
    }

    @Test fun `successful result is reused but metadata settings revision generation and ttl invalidate it`() = runTest {
        var now = 0L
        var reads = 0
        val resolver = ServerLyricsResolver { now }
        val server: suspend () -> ServerLyricsResult = { reads++; catalog() }
        val online: suspend (EditableLyricMatchRequest) -> List<RankedEditableLyricMatch> = { listOf(match()) }
        val first = resolver.resolve(song, true, 0, 0, server, online)
        assertEquals(first, resolver.resolve(song, true, 0, 0, server, online))
        assertEquals(1, reads)
        resolver.resolve(song.copy(album = "Other release"), true, 0, 0, server, online)
        resolver.resolve(song, false, 0, 0, server, online)
        resolver.resolve(song, true, 1, 0, server, online)
        resolver.resolve(song, true, 0, 1, server, online)
        now = 60_000_000_001L
        resolver.resolve(song, true, 0, 0, server, online)
        assertEquals(6, reads)
        resolver.clear()
        resolver.resolve(song, true, 0, 0, server, online)
        assertEquals(7, reads)
    }

    @Test fun `equal track ids on distinct servers cannot share cached lyrics`() = runTest {
        val resolver = ServerLyricsResolver()
        val other = ServerSongRef("00000000-0000-0000-0000-000000000002", ref.songId)
        val otherSong = song.copy(id = other.numericId, audioId = other.audioId, mediaUri = other.mediaUri)
        resolver.resolve(song, true, 0, 0, { catalog(LyricEntry("first", 0, 1000)) }, { error("unused") })
        val result = resolver.resolve(otherSong, true, 0, 0, { catalog(LyricEntry("second", 0, 1000)) }, { error("unused") })
        assertEquals("second", result.lyrics.single().text)
    }

    @Test fun `cancellation never becomes an online fallback or a cached result`() = runTest {
        val resolver = ServerLyricsResolver()
        var matched = false
        val deferred = async {
            resolver.resolve(song, true, 0, 0, { throw CancellationException("left song") }, { matched = true; listOf(match()) })
        }
        runCurrent()
        assertTrue(deferred.isCancelled)
        assertFalse(matched)
        val entered = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<List<RankedEditableLyricMatch>>()
        val online = async {
            resolver.resolve(song, true, 0, 0, { catalog() }, { entered.complete(Unit); pending.await() })
        }
        entered.await(); online.cancel(); runCurrent()
        val result = resolver.resolve(song, true, 0, 0, { catalog() }, { listOf(match()) })
        assertTrue(result.matchedOnline)
    }

    @Test fun `incomplete identity leaves automatic matching to manual editor`() = runTest {
        for (incomplete in listOf(song.copy(name = ""), song.copy(artist = ""), song.copy(durationMs = 0))) {
            assertTrue(ServerLyricsResolver().resolve(incomplete, true, 0, 0,
                { catalog() }, { error("insufficient identity") }).lyrics.isEmpty())
        }
    }

    @Test fun `concurrent resolution keeps the first canonical bundle without overwriting cache`() = runTest {
        val resolver = ServerLyricsResolver()
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondCandidate = RankedEditableLyricMatch(
            candidate = EditableLyricMatchCandidate(
                "456", EditableLyricMatchSource.QQ_MUSIC, "Song", "Artist", "Album", 180_000,
                "[00:01.00]Second", translatedLyrics = "[00:01.00]第二候选翻译"
            ),
            score = 95, durationDeltaMs = 0, confidence = EditableLyricMatchConfidence.HIGH
        )
        val second = async {
            resolver.resolve(song, true, 0, 0, { catalog() }, {
                firstEntered.await()
                listOf(secondCandidate)
            })
        }
        val first = async {
            resolver.resolve(song, true, 0, 0, { catalog() }, {
                firstEntered.complete(Unit)
                releaseFirst.await()
                listOf(match())
            })
        }
        runCurrent()
        val secondResult = second.await()
        releaseFirst.complete(Unit)
        val firstResult = first.await()
        assertEquals(listOf("Second"), secondResult.lyrics.map { it.text })
        assertEquals(secondResult, firstResult)
        assertEquals(secondResult, resolver.resolve(song, true, 0, 0, { error("cached") }, { error("cached") }))
    }

    @Test fun `server album names never turn surrogate ids into netease lyric ids`() {
        assertNull(resolveKnownNeteaseLyricSongId(song.copy(id = 1234, album = SongSourceTags.NETEASE + " special edition")))
        assertEquals(4321L, resolveKnownNeteaseLyricSongId(song.copy(matchedLyricSource = MusicPlatform.CLOUD_MUSIC, matchedSongId = "4321")))
    }

    @Test fun `matched source is preserved only for online fallback results`() = runTest {
        val resolver = ServerLyricsResolver()
        val kugouMatch = RankedEditableLyricMatch(
            candidate = EditableLyricMatchCandidate(
                "kg-1", EditableLyricMatchSource.KUGOU, "Song", "Artist", "Album", 180_000, "[00:01.00]Kugou"
            ),
            score = 100, durationDeltaMs = 0, confidence = EditableLyricMatchConfidence.HIGH
        )
        val fallback = resolver.resolve(song, true, 0, 0, { catalog() }, { listOf(kugouMatch) })
        assertEquals(EditableLyricMatchSource.KUGOU, fallback.matchedSource)
        assertEquals(EditableLyricMatchSource.KUGOU, resolver.peekMatchedSource(song, true, 0, 0))

        val other = song.copy(name = "Server Owned")
        val native = resolver.resolve(other, true, 0, 0, { catalog(LyricEntry("native", 0, 1000)) }, { error("unused") })
        assertNull(native.matchedSource)
        assertNull(resolver.peekMatchedSource(other, true, 0, 0))
    }

    @Test fun `companion lookup stays pinned to active bundle after ttl while primary refreshes`() = runTest {
        var now = 0L
        val resolver = ServerLyricsResolver(clockNanos = { now })
        val firstMatch = match()
        val qqCandidate = RankedEditableLyricMatch(
            candidate = EditableLyricMatchCandidate(
                "456", EditableLyricMatchSource.QQ_MUSIC, "Song", "Artist", "Album", 180_000,
                "[00:01.00]QQ", translatedLyrics = "[00:01.00]QQ翻译"
            ),
            score = 95, durationDeltaMs = 0, confidence = EditableLyricMatchConfidence.HIGH
        )
        var current = listOf(firstMatch)
        val initial = resolver.resolve(song, true, 0, 0, { catalog() }, { current })
        assertEquals(EditableLyricMatchSource.CLOUD_MUSIC, initial.matchedSource)

        now = 61_000_000_000L
        current = listOf(qqCandidate)
        val companion = resolver.resolve(song, true, 0, 0, { catalog() }, { error("must reuse active bundle") }, reuseExpiredEntry = true)
        assertEquals(initial, companion)
        assertEquals(EditableLyricMatchSource.CLOUD_MUSIC, resolver.peekMatchedSource(song, true, 0, 0))

        val refreshed = resolver.resolve(song, true, 0, 0, { catalog() }, { current }, reuseExpiredEntry = false)
        assertEquals(EditableLyricMatchSource.QQ_MUSIC, refreshed.matchedSource)
        assertEquals(listOf("QQ翻译"), refreshed.translatedLyrics.map { it.text })
    }

    @Test fun `translations supplied with a catalog lyric survive`() = runTest {
        val supplied = ServerLyricsResult(
            listOf(LyricEntry("line", 0, 1000)), translatedLyrics = listOf(LyricEntry("译文", 0, 1000))
        )
        val resolved = ServerLyricsResolver().resolve(song, true, 0, 0, { supplied }, { error("unused") })
        assertEquals(supplied.translatedLyrics, resolved.translatedLyrics)
        assertFalse(resolved.matchedOnline)
    }

    private fun catalog(vararg lyrics: LyricEntry) = ServerLyricsResult(lyrics.toList())
}
