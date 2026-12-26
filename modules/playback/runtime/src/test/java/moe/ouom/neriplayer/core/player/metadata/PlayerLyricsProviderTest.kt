package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.data.settings.playback.sanitized

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.model.server.ServerRadioRef
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.network.http.isTransientHttp2StreamReset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import android.app.Application
import android.util.LruCache
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.lyrics.repository.LrcLibLyricsRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import org.mockito.Mockito

class PlayerLyricsProviderTest {
    private class TestLyricsCache : PlayerLyricsProvider.NeteaseLyricsCacheStore {
        private val values = mutableMapOf<Long, NeteaseLyricsCacheEntry>()

        override fun get(songId: Long): NeteaseLyricsCacheEntry? = values[songId]

        override fun put(songId: Long, entry: NeteaseLyricsCacheEntry) {
            values[songId] = entry
        }

        fun clear() {
            values.clear()
        }
    }

    @Test
    fun `resolveLocalLyricOverrideState keeps blank local override as cleared`() {
        assertEquals(LocalLyricOverrideState.ABSENT, resolveLocalLyricOverrideState(null))
        assertEquals(LocalLyricOverrideState.CLEARED, resolveLocalLyricOverrideState(""))
        assertEquals(LocalLyricOverrideState.CLEARED, resolveLocalLyricOverrideState("   "))
        assertEquals(LocalLyricOverrideState.PRESENT, resolveLocalLyricOverrideState("[00:00.00]歌词"))
    }

    @Test
    fun `resolveLocalFirstLyricText keeps local blank override ahead of stored and downloaded text`() {
        assertEquals(
            "[00:01.00]local",
            resolveLocalFirstLyricText(
                localLyric = "[00:01.00]local",
                storedLyric = "[00:01.00]stored",
                downloadedLyric = "[00:01.00]downloaded"
            )
        )
        assertEquals(
            "",
            resolveLocalFirstLyricText(
                localLyric = "",
                storedLyric = "[00:01.00]stored",
                downloadedLyric = "[00:01.00]downloaded"
            )
        )
        assertEquals(
            "[00:01.00]downloaded",
            resolveLocalFirstLyricText(
                localLyric = null,
                storedLyric = null,
                downloadedLyric = "[00:01.00]downloaded"
            )
        )
        assertEquals(
            "[00:01.00]stored",
            resolveLocalFirstLyricText(
                localLyric = null,
                storedLyric = "[00:01.00]stored",
                downloadedLyric = "[00:01.00]downloaded"
            )
        )
    }

    @Test
    fun `managed downloads prefer indexed sidecar text for every lyric variant`() {
        assertEquals(
            "downloaded",
            resolveLyricTextForPlayback(
                isManagedLocalDownload = true,
                localLyric = "local",
                storedLyric = "stored",
                downloadedLyric = "downloaded"
            )
        )
        assertEquals(
            "local",
            resolveLyricTextForPlayback(
                isManagedLocalDownload = true,
                localLyric = "local",
                storedLyric = "stored",
                downloadedLyric = null
            )
        )
        assertEquals(
            "stored",
            resolveLyricTextForPlayback(
                isManagedLocalDownload = true,
                localLyric = null,
                storedLyric = "stored",
                downloadedLyric = null
            )
        )
        assertEquals(
            "local",
            resolveLyricTextForPlayback(
                isManagedLocalDownload = false,
                localLyric = "local",
                storedLyric = "stored",
                downloadedLyric = "downloaded"
            )
        )
    }

    @Test
    fun `local songs never load remote lyrics`() {
        val song = SongItem(
            id = 1L,
            name = "Local",
            artist = "Artist",
            album = "Local Files",
            albumId = 0L,
            durationMs = 180_000L,
            coverUrl = null,
            mediaUri = "/tmp/local.mp3"
        )

        assertFalse(shouldLoadRemoteLyrics(song))
    }

    @Test
    fun `managed local downloads still read downloaded lyrics before remote fallback`() {
        val song = SongItem(
            id = 1L,
            name = "Downloaded",
            artist = "Artist",
            album = "Local Files",
            albumId = 0L,
            durationMs = 180_000L,
            coverUrl = null,
            mediaUri = "content://downloads/audio/song.mp3"
        )

        assertTrue(
            shouldReadManagedDownloadLyrics(
                song = song,
                isManagedLocalDownload = true
            )
        )
        assertFalse(
            shouldReadManagedDownloadLyrics(
                song = song,
                isManagedLocalDownload = false
            )
        )
        assertFalse(shouldLoadRemoteLyrics(song))
    }

    @Test
    fun `remote songs keep remote lyric loading enabled`() {
        val song = SongItem(
            id = 2L,
            name = "Remote",
            artist = "Artist",
            album = "Album",
            albumId = 1L,
            durationMs = 180_000L,
            coverUrl = null,
            mediaUri = "https://example.com/audio.mp3"
        )

        assertTrue(shouldLoadRemoteLyrics(song))
    }

    @Test
    fun `preferred source runs before stored lyrics for remote songs`() {
        val remoteSong = SongItem(
            id = 2L,
            name = "Signal",
            artist = "Artist One",
            album = "Album",
            albumId = 1L,
            durationMs = 240_000L,
            coverUrl = null,
            matchedLyric = "[00:01.00]Previously downloaded lyrics"
        )

        assertTrue(shouldTryPreferredLyricSource(remoteSong, LyricSourcePreference.Kugou))
        assertFalse(shouldTryPreferredLyricSource(remoteSong, LyricSourcePreference.Automatic))
        val station = ServerRadioRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "one").toSong("Night", "radio.test", null)
        assertFalse(shouldTryPreferredLyricSource(station, LyricSourcePreference.Kugou))
        assertFalse(
            shouldTryPreferredLyricSource(
                remoteSong.copy(matchedLyric = ""),
                LyricSourcePreference.Kugou
            )
        )
        assertFalse(
            shouldTryPreferredLyricSource(
                remoteSong.copy(mediaUri = "/tmp/local.mp3"),
                LyricSourcePreference.Kugou
            )
        )
    }

    @Test
    fun `preferred source fills absent edited variants and is skipped only when every edited track is supplied`() {
        val base = SongItem(2, "Signal", "Artist One", "netease", 0, 240_000, null,
            lyricSyncEdited = true, lyricSyncRevision = 20)
        listOf(
            base.copy(matchedLyric = "[00:01.00]user original"),
            base.copy(matchedTranslatedLyric = "[00:01.00]user translation"),
            base.copy(matchedRomanizedLyric = "[00:01.00]user romanized"),
            base.copy(matchedLyric = "")
        ).forEach { edited ->
            assertTrue(shouldTryPreferredLyricSource(edited, LyricSourcePreference.Kugou))
        }
        assertFalse(shouldTryPreferredLyricSource(base.copy(matchedLyric = "", matchedTranslatedLyric = "", matchedRomanizedLyric = ""),
            LyricSourcePreference.Kugou))
        assertFalse(shouldTryPreferredLyricSource(base.copy(matchedLyric = "original", matchedTranslatedLyric = "translation", matchedRomanizedLyric = "romanized"),
            LyricSourcePreference.Kugou))
        assertTrue(shouldTryPreferredLyricSource(base.copy(matchedLyric = "cache", lyricSyncEdited = false),
            LyricSourcePreference.Kugou))
        for (marker in listOf(null, false)) {
            assertFalse(shouldTryPreferredLyricSource(base.copy(matchedLyric = "", lyricSyncEdited = marker), LyricSourcePreference.Kugou))
        }
    }

    @Test
    fun `public lyric getters return supplied edited track before preferred or storage dependencies`() = runTest {
        for (text in listOf("[00:01.00]user", "")) {
            val dependencies = LyricGetterDependencies()
            val base = SongItem(2, "Signal", "Artist", "netease", 0, 60_000, null,
                lyricSyncEdited = true, lyricSyncRevision = 20)
            val original = PlayerLyricsProvider.getLyrics(base.copy(matchedLyric = text), dependencies.application,
                dependencies.netease, dependencies.neteaseCache, dependencies.youtube, dependencies.lrcLib,
                dependencies.matcher, dependencies.amll, true, true, LyricSourcePreference.Kugou, dependencies.youtubeCache,
                "bili", dependencies.biliClient, BiliSubtitleLyricsOptions())
            val translated = PlayerLyricsProvider.getTranslatedLyrics(base.copy(matchedTranslatedLyric = text), dependencies.application,
                dependencies.netease, dependencies.neteaseCache, dependencies.matcher, true,
                LyricSourcePreference.Kugou, dependencies.youtubeCache, "bili", dependencies.biliClient, BiliSubtitleLyricsOptions())
            val romanized = PlayerLyricsProvider.getRomanizedLyrics(base.copy(matchedRomanizedLyric = text), dependencies.application,
                dependencies.netease, dependencies.neteaseCache, dependencies.matcher, true, LyricSourcePreference.Kugou) { throw AssertionError("timed text needs no original") }
            val expected = if (text.isEmpty()) emptyList() else listOf("user")
            assertEquals(expected, original.map { it.text })
            assertEquals(expected, translated.map { it.text })
            assertEquals(expected, romanized.map { it.text })
            Mockito.verifyNoInteractions(dependencies.application, dependencies.netease, dependencies.neteaseCache,
                dependencies.youtube, dependencies.lrcLib, dependencies.matcher, dependencies.amll, dependencies.youtubeCache,
                dependencies.biliClient)
        }
    }

    @Test
    fun `bilibili cc original marker only covers unedited streaming songs`() {
        val base = SongItem(
            170001L, "Signal", "UP", "Bilibili|101|BV17x411w7KC", 0L, 60_000L, null,
            channelId = "bilibili", audioId = "170001", subAudioId = "101"
        )
        PlayerLyricsProvider.markBiliCcOriginal(base, fromCc = true)
        assertTrue(PlayerLyricsProvider.isBiliCcOriginal(base))
        assertFalse(
            PlayerLyricsProvider.isBiliCcOriginal(
                base.copy(matchedLyric = "[00:01.00]stored")
            )
        )
        assertFalse(PlayerLyricsProvider.isBiliCcOriginal(base.copy(lyricSyncEdited = true)))

        PlayerLyricsProvider.markBiliCcOriginal(base, fromCc = false)
        assertFalse(PlayerLyricsProvider.isBiliCcOriginal(base))
    }

    @Test
    fun `disabled bilibili subtitle options skip the client entirely`() = runTest {
        val client = Mockito.mock(BiliClient::class.java)
        val song = SongItem(
            170001L, "Signal", "UP", "Bilibili|101|BV17x411w7KC", 0L, 60_000L, null,
            channelId = "bilibili", audioId = "170001", subAudioId = "101"
        )

        val lyrics = PlayerLyricsProvider.loadBiliSubtitleLyrics(
            song = song,
            biliClient = client,
            options = BiliSubtitleLyricsOptions(enabled = false)
        )

        assertTrue(lyrics.lyrics.isEmpty())
        Mockito.verifyNoInteractions(client)
    }

    private class LyricGetterDependencies {
        val application = mock<Application>()
        val netease = mock<NeteaseClient>()
        val neteaseCache = mock<LruCache<Long, NeteaseLyricsCacheEntry>>()
        val youtube = mock<YouTubeMusicClient>()
        val youtubeCache = mock<LruCache<String, YouTubeMusicLyricsCacheEntry>>()
        val lrcLib = mock<LrcLibLyricsRepository>()
        val matcher = mock<EditableLyricsMatcher>()
        val amll = mock<AmllLyricsRepository>()
        val biliClient = mock<BiliClient>()
        private inline fun <reified T : Any> mock(): T = Mockito.mock(T::class.java)
    }

    @Test
    fun `confirmed original translation and romanization keep supplied text and explicit clears`() {
        val edited = SongItem(2, "Signal", "Artist", "__local_files__", 0, 60_000, null,
            lyricSyncEdited = true, lyricSyncRevision = 20,
            matchedLyric = "[00:01.00]original", matchedTranslatedLyric = "[00:01.00]translation",
            matchedRomanizedLyric = "[00:01.00]romanized",
            originalLyric = "old original", originalTranslatedLyric = "old translation", originalRomanizedLyric = "old romanized")
        val variants = listOf(edited.matchedLyric, edited.matchedTranslatedLyric, edited.matchedRomanizedLyric)
        assertEquals(listOf("original", "translation", "romanized"), variants.map { text ->
            PlayerLyricsProvider.parseConfirmedUserLyricEntries(edited, text)?.single()?.text
        })
        assertTrue(PlayerLyricsProvider.parseConfirmedUserLyricEntries(edited, "")!!.isEmpty())
        assertNull(PlayerLyricsProvider.parseConfirmedUserLyricEntries(edited, null))
        for (marker in listOf(null, false)) {
            assertNull(PlayerLyricsProvider.parseConfirmedUserLyricEntries(edited.copy(lyricSyncEdited = marker), edited.matchedLyric))
        }
    }

    @Test
    fun `confirmed romanization without timestamps follows the original in use`() = runTest {
        val edited = SongItem(2, "Signal", "Artist", "__local_files__", 0, 60_000, null, lyricSyncEdited = true,
            matchedRomanizedLyric = "aoi sora\nchiisana yume")
        val lines = listOf(LyricEntry("青い空", 1_000L, 5_000L), LyricEntry("小さな夢", 5_000L, 9_000L))
        suspend fun read(song: SongItem, original: List<LyricEntry> = lines) =
            PlayerLyricsProvider.confirmedRomanizedLyrics(song) { original }?.map { it.text to it.startTimeMs }
        assertEquals(listOf("aoi sora" to 1_000L, "chiisana yume" to 5_000L), read(edited))
        assertEquals(listOf("aoi" to 2_000L), read(edited.copy(matchedRomanizedLyric = "[00:02.00]aoi")))
        val none = emptyList<Pair<String, Long>>()
        assertEquals(none, read(edited.copy(matchedRomanizedLyric = "")))
        assertEquals(none, read(edited, original = emptyList()))
        for (unset in listOf(edited.copy(matchedRomanizedLyric = null), edited.copy(lyricSyncEdited = false))) assertNull(read(unset))
    }

    @Test
    fun `romanization whose own times are refused is not shown another way`() = runTest {
        val edited = SongItem(2, "Signal", "Artist", "__local_files__", 0, 0, null, lyricSyncEdited = true)
        val lines = List(3) { LyricEntry("青い空", it * 1_000L, it * 1_000L + 900L) }
        val words = listOf("aoi", "sora", "yume")
        for (text in listOf(words.joinToString("\n") { "[00:01.00]$it" }, words.joinToString("\n") { "$it[00:01.00]" },
            words.joinToString("\n") { "[0, 1000](0,1000,0)$it" })) {
            assertEquals(text, emptyList<LyricEntry>(), PlayerLyricsProvider.confirmedRomanizedLyrics(edited.copy(matchedRomanizedLyric = text)) { lines })
        }
        val otherFormat = edited.copy(matchedRomanizedLyric = "1\n00:00:01,000 --> 00:00:04,000\naoi sora")
        assertEquals(emptyList<LyricEntry>(), PlayerLyricsProvider.confirmedRomanizedLyrics(otherFormat) {
            throw AssertionError("the original is only read for plain text")
        })
        val sameTime = List(3) { LyricEntry("あ", 1_000L, 2_000L) } + List(4) { LyricEntry("きみのこえ", 9_000L + it, 9_001L + it) }
        val untimed = edited.copy(matchedRomanizedLyric = "a\na\na")
        assertEquals(emptyList<LyricEntry>(), PlayerLyricsProvider.confirmedRomanizedLyrics(untimed) { sameTime })
    }

    @Test
    fun `isTransientHttp2StreamReset detects cancel and refused stream failures`() {
        assertTrue(IOException("stream was reset: CANCEL").isTransientHttp2StreamReset())

        val wrapped = IOException("lyric request failed").apply {
            addSuppressed(IOException("stream was reset: REFUSED_STREAM"))
        }
        assertTrue(wrapped.isTransientHttp2StreamReset())
    }

    @Test
    fun `isTransientHttp2StreamReset keeps normal network failures visible`() {
        assertFalse(IOException("timeout").isTransientHttp2StreamReset())
        assertFalse(IOException("stream was reset: INTERNAL_ERROR").isTransientHttp2StreamReset())
    }

    @Test
    fun `extractPreferredNeteaseLyricContent prefers yrc over lrc`() {
        val payload = """
            {
              "code": 200,
              "yrc": {
                "lyric": "[12580,3470](12580,250,0)难(12830,300,0)以(13130,200,0)忘记"
              },
              "lrc": {
                "lyric": "[00:12.58]难以忘记"
              }
            }
        """.trimIndent()

        val preferred = extractPreferredNeteaseLyricContent(payload)
        val parsed = parseNeteaseLyricsAuto(preferred)

        assertEquals("[12580,3470](12580,250,0)难(12830,300,0)以(13130,200,0)忘记", preferred)
        assertEquals("难以忘记", parsed.single().text)
        assertNotNull(parsed.single().words)
        assertEquals(3, parsed.single().words!!.size)
    }

    @Test
    fun `extractPreferredNeteaseLyricContent falls back to lrc when yrc missing`() {
        val payload = """
            {
              "code": 200,
              "lrc": {
                "lyric": "[00:12.58]难以忘记"
              }
            }
        """.trimIndent()

        val preferred = extractPreferredNeteaseLyricContent(payload)
        val parsed = parseNeteaseLyricsAuto(preferred)

        assertEquals("[00:12.58]难以忘记", preferred)
        assertEquals("难以忘记", parsed.single().text)
        assertNull(parsed.single().words)
    }

    @Test
    fun `parseNeteaseLyricsAuto parses ttml word timings`() {
        val rawLyrics = """
            <tt xmlns="http://www.w3.org/ns/ttml">
                <body>
                    <div>
                        <p begin="00:01.000" end="00:02.000">
                            <span begin="00:01.000" end="00:01.500">Hello</span>
                            <span begin="00:01.500" end="00:02.000">World</span>
                        </p>
                    </div>
                </body>
            </tt>
        """.trimIndent()

        val parsed = parseNeteaseLyricsAuto(rawLyrics)

        assertEquals("HelloWorld", parsed.single().text)
        assertNotNull(parsed.single().words)
        assertEquals(2, parsed.single().words!!.size)
    }

    @Test
    fun `parseNeteaseLyricsAuto ignores malformed yrc timestamps`() {
        val parsed = parseNeteaseLyricsAuto(
            "[99999999999999999999,10](0,10,0)bad"
        )

        assertTrue(parsed.isEmpty())
    }

    @Test
    fun `parseNeteaseYrc keeps empty word segments without shifting text`() {
        val parsed = parseNeteaseLyricsAuto(
            "[100,200](100,50,0)(150,50,0)字"
        )

        assertEquals("字", parsed.single().text)
        assertEquals(2, parsed.single().words?.size)
        assertEquals(0, parsed.single().words?.first()?.charCount)
        assertEquals(1, parsed.single().words?.last()?.charCount)
    }

    @Test
    fun `extractRomanizedNeteaseLyricContent reads romalrc`() {
        val payload = """
            {
              "code": 200,
              "romalrc": {
                "lyric": "[00:23.88]1/3 6 5 no ki ma gu re de"
              }
            }
        """.trimIndent()

        val romanized = extractRomanizedNeteaseLyricContent(payload)
        val parsed = parseNeteaseLyricsAuto(romanized)

        assertEquals("[00:23.88]1/3 6 5 no ki ma gu re de", romanized)
        assertEquals("1/3 6 5 no ki ma gu re de", parsed.single().text)
    }

    @Test
    fun `buildNeteaseLyricsCacheEntry parses original translated and romanized lyrics from one payload`() {
        val payload = """
            {
              "code": 200,
              "yrc": {
                "lyric": "[12580,3470](12580,250,0)难(12830,300,0)以(13130,200,0)忘记"
              },
              "tlyric": {
                "lyric": "[00:12.58]hard to forget"
              },
              "romalrc": {
                "lyric": "[00:12.58]na n yi wang ji"
              }
            }
        """.trimIndent()

        val entry = PlayerLyricsProvider.buildNeteaseLyricsCacheEntry(payload)

        assertEquals(
            "[12580,3470](12580,250,0)难(12830,300,0)以(13130,200,0)忘记",
            entry.preferredLyricText
        )
        assertEquals("难以忘记", entry.preferredLyricEntries.single().text)
        assertEquals("hard to forget", entry.translatedLyricEntries.single().text)
        assertEquals("[00:12.58]na n yi wang ji", entry.romanizedLyricText)
        assertEquals("na n yi wang ji", entry.romanizedLyricEntries.single().text)
    }

    @Test
    fun `cold NetEase lyric loads are deduplicated per song`() = runTest {
        val cache = TestLyricsCache()
        val releaseLoader = CompletableDeferred<Unit>()
        var loadCount = 0
        val loader: suspend (Long) -> String = {
            loadCount += 1
            releaseLoader.await()
            """{"lrc":{"lyric":"[00:01.00]line"}}"""
        }

        val first = async {
            PlayerLyricsProvider.getOrLoadNeteaseLyricsCacheEntry(11L, cache, loader)
        }
        val second = async {
            PlayerLyricsProvider.getOrLoadNeteaseLyricsCacheEntry(11L, cache, loader)
        }
        yield()

        assertEquals(1, loadCount)
        releaseLoader.complete(Unit)
        val firstEntry = first.await()
        assertNotNull(cache.get(11L))
        assertEquals(firstEntry, second.await())
        assertEquals(1, loadCount)
    }

    @Test
    fun `an error reply is never kept as lyrics`() = runTest {
        val cache = TestLyricsCache()
        val replies = ArrayDeque(listOf("""{"code":301,"msg":"login"}""", """{"code":-460}""", """{"code":200,"lrc":{"lyric":"[00:01.00]line"}}"""))
        val loader: suspend (Long) -> String = { replies.removeFirst() }

        repeat(2) {
            PlayerLyricsProvider.getOrLoadNeteaseLyricsCacheEntry(13L, cache, loader)
            assertNull(cache.get(13L))
        }
        val entry = PlayerLyricsProvider.getOrLoadNeteaseLyricsCacheEntry(13L, cache, loader)

        assertEquals("line", entry.preferredLyricEntries.single().text)
        assertNotNull(cache.get(13L))
    }

    @Test
    fun `cold NetEase lyric load does not repopulate cache after clearing`() = runTest {
        val cache = TestLyricsCache()
        val loaderStarted = CompletableDeferred<Unit>()
        val releaseLoader = CompletableDeferred<Unit>()
        val loader: suspend (Long) -> String = {
            loaderStarted.complete(Unit)
            releaseLoader.await()
            """{"lrc":{"lyric":"[00:01.00]line"}}"""
        }

        val request = async {
            PlayerLyricsProvider.getOrLoadNeteaseLyricsCacheEntry(12L, cache, loader)
        }
        loaderStarted.await()
        cache.clear()
        PlayerLyricsProvider.clearLyricsCaches()
        releaseLoader.complete(Unit)
        request.await()

        assertNull(cache.get(12L))
    }

    @Test
    fun buildNeteaseLyricsCacheEntryRejectsCollapsedTimedLyrics() {
        val payload = """
            {
              "code": 200,
              "lrc": {
                "lyric": "[00:00.00]First line\n[00:00.00]Second line\n[00:00.00]Third line"
              }
            }
        """.trimIndent()

        val entry = PlayerLyricsProvider.buildNeteaseLyricsCacheEntry(payload)

        assertTrue(entry.preferredLyricEntries.isEmpty())
    }

    @Test
    fun hasCollapsedLyricEntryTimelineDetectsCachedZeroTimestampLyrics() {
        val entries = listOf(
            LyricEntry(text = "First", startTimeMs = 0L, endTimeMs = 0L),
            LyricEntry(text = "Second", startTimeMs = 0L, endTimeMs = 0L),
            LyricEntry(text = "Third", startTimeMs = 0L, endTimeMs = 0L)
        )

        assertTrue(hasCollapsedLyricEntryTimeline(entries))
    }

    @Test
    fun sanitizeYouTubeLyricsCacheEntryDropsCollapsedPrimaryTimeline() {
        val entry = YouTubeMusicLyricsCacheEntry(
            lyrics = listOf(
                LyricEntry(text = "First", startTimeMs = 0L, endTimeMs = 0L),
                LyricEntry(text = "Second", startTimeMs = 0L, endTimeMs = 0L),
                LyricEntry(text = "Third", startTimeMs = 0L, endTimeMs = 0L)
            )
        )

        assertNull(sanitizeYouTubeMusicLyricsCacheEntry(entry))
    }

    @Test
    fun sanitizeYouTubeLyricsCacheEntryDropsCollapsedTranslationAndAllowsRetry() {
        val entry = YouTubeMusicLyricsCacheEntry(
            lyrics = listOf(
                LyricEntry(text = "First", startTimeMs = 1_000L, endTimeMs = 2_000L),
                LyricEntry(text = "Second", startTimeMs = 3_000L, endTimeMs = 4_000L),
                LyricEntry(text = "Third", startTimeMs = 5_000L, endTimeMs = 6_000L)
            ),
            translatedLyrics = listOf(
                LyricEntry(text = "One", startTimeMs = 0L, endTimeMs = 0L),
                LyricEntry(text = "Two", startTimeMs = 0L, endTimeMs = 0L),
                LyricEntry(text = "Three", startTimeMs = 0L, endTimeMs = 0L)
            ),
            translationLookupComplete = true
        )

        val sanitized = sanitizeYouTubeMusicLyricsCacheEntry(entry)

        assertEquals(entry.lyrics, sanitized?.lyrics)
        assertTrue(sanitized?.translatedLyrics.isNullOrEmpty())
        assertEquals(false, sanitized?.translationLookupComplete)
    }

    @Test
    fun selectDurationMatchedExternalLyricsKeepsOriginalAndTranslationFromOneCandidate() {
        val selected = PlayerLyricsProvider.selectDurationMatchedExternalLyrics(
            expectedDurationMs = 240_000L,
            expectedTitle = "Correct song",
            expectedArtist = "Correct artist",
            candidates = listOf(
                EditableLyricMatchCandidate(
                    id = "correct",
                    source = EditableLyricMatchSource.CLOUD_MUSIC,
                    title = "Correct song",
                    artist = "Correct artist",
                    durationMs = 240_000L,
                    lyrics = "[00:01.00]Correct original"
                ),
                EditableLyricMatchCandidate(
                    id = "other",
                    source = EditableLyricMatchSource.QQ_MUSIC,
                    title = "Other song",
                    artist = "Other artist",
                    durationMs = 241_000L,
                    lyrics = "[00:01.00]Other original",
                    translatedLyrics = "[00:01.00]Wrong translation"
                )
            )
        )

        assertEquals("Correct original", selected?.lyrics?.single()?.text)
        assertTrue(selected?.translatedLyrics.isNullOrEmpty())
    }

    @Test
    fun selectDurationMatchedExternalLyricsRejectsSameDurationWrongSong() {
        val selected = PlayerLyricsProvider.selectDurationMatchedExternalLyrics(
            expectedDurationMs = 240_000L,
            expectedTitle = "Signal",
            expectedArtist = "Artist One",
            candidates = listOf(
                EditableLyricMatchCandidate(
                    id = "wrong",
                    source = EditableLyricMatchSource.CLOUD_MUSIC,
                    title = "Average",
                    artist = "Other Artist",
                    durationMs = 240_000L,
                    lyrics = "[00:01.00]Wrong song lyrics"
                )
            )
        )

        assertNull(selected)
    }

    @Test
    fun selectRankedDurationMatchedExternalLyricsPrefersConfiguredSourceOrder() {
        val selected = PlayerLyricsProvider.selectRankedDurationMatchedExternalLyrics(
            expectedDurationMs = 240_000L,
            expectedTitle = "Signal",
            expectedArtist = "Artist One",
            matches = listOf(
                rankedCandidate(
                    id = "lrclib",
                    source = EditableLyricMatchSource.LRCLIB,
                    score = 200,
                    lyrics = "[00:01.00]LRCLIB original"
                ),
                rankedCandidate(
                    id = "qq",
                    source = EditableLyricMatchSource.QQ_MUSIC,
                    score = 160,
                    lyrics = "[00:01.00]QQ original"
                ),
                rankedCandidate(
                    id = "kugou",
                    source = EditableLyricMatchSource.KUGOU,
                    score = 80,
                    lyrics = "[00:01.00]Kugou original"
                )
            )
        )

        assertEquals(EditableLyricMatchSource.KUGOU, selected?.source)
        assertEquals("Kugou original", selected?.lyrics?.single()?.text)
    }

    @Test
    fun selectRankedDurationMatchedExternalLyricsSkipsLowConfidenceAutoCandidates() {
        val selected = PlayerLyricsProvider.selectRankedDurationMatchedExternalLyrics(
            expectedDurationMs = 240_000L,
            expectedTitle = "Signal",
            expectedArtist = "Artist One",
            matches = listOf(
                rankedCandidate(
                    id = "low",
                    source = EditableLyricMatchSource.KUGOU,
                    confidence = EditableLyricMatchConfidence.LOW,
                    lyrics = "[00:01.00]Low confidence"
                ),
                rankedCandidate(
                    id = "medium",
                    source = EditableLyricMatchSource.CLOUD_MUSIC,
                    confidence = EditableLyricMatchConfidence.MEDIUM,
                    lyrics = "[00:01.00]Medium confidence"
                )
            )
        )

        assertNull(selected)
    }

    @Test
    fun selectRankedDurationMatchedExternalLyricsRejectsTitleAliasForAutomaticUse() {
        val selected = PlayerLyricsProvider.selectRankedDurationMatchedExternalLyrics(
            expectedDurationMs = 240_000L,
            expectedTitle = "Signal",
            expectedArtist = "Artist One",
            matches = listOf(
                rankedCandidate(
                    id = "alias",
                    source = EditableLyricMatchSource.KUGOU,
                    title = "Signal performance",
                    artist = "Artist One",
                    lyrics = "[00:01.00]Alias lyrics"
                )
            )
        )

        assertNull(selected)
    }

    @Test
    fun selectFirstUsableAutomaticExternalLyricsRequiresKnownCompatibleDuration() {
        val matches = listOf(
            rankedCandidate(
                id = "unknown",
                source = EditableLyricMatchSource.KUGOU,
                durationMs = 0L,
                lyrics = "[00:01.00]Unknown duration"
            ),
            rankedCandidate(
                id = "different-version",
                source = EditableLyricMatchSource.KUGOU,
                durationMs = 300_000L,
                lyrics = "[00:01.00]Different version"
            ),
            rankedCandidate(
                id = "compatible",
                source = EditableLyricMatchSource.KUGOU,
                durationMs = 242_000L,
                lyrics = "[00:01.00]Compatible version"
            )
        )

        val selected = PlayerLyricsProvider.selectFirstUsableAutomaticExternalLyrics(
            expectedDurationMs = 240_000L,
            expectedTitle = "Signal",
            expectedArtist = "Artist One",
            matches = matches
        )

        assertEquals("Compatible version", selected?.lyrics?.single()?.text)
        assertNull(
            PlayerLyricsProvider.selectFirstUsableAutomaticExternalLyrics(
                expectedDurationMs = 0L,
                expectedTitle = "Signal",
                expectedArtist = "Artist One",
                matches = matches
            )
        )
    }

    @Test
    fun loadFirstUsableAutomaticExternalLyricsStopsAtFirstUsableSource() = runTest {
        val visitedSources = mutableListOf<EditableLyricMatchSource>()

        val selected = PlayerLyricsProvider.loadFirstUsableAutomaticExternalLyrics(
            request = automaticLyricRequest(),
            expectedDurationMs = 240_000L,
            expectedTitle = "Signal",
            expectedArtist = "Artist One"
        ) { source ->
            visitedSources += source
            when (source) {
                EditableLyricMatchSource.KUGOU -> listOf(
                    rankedCandidate(
                        id = "kugou",
                        source = source,
                        lyrics = "[00:01.00]Kugou original"
                    )
                )
                else -> error("lower priority source should not be queried: $source")
            }
        }

        assertEquals(EditableLyricMatchSource.KUGOU, selected?.source)
        assertEquals(listOf(EditableLyricMatchSource.KUGOU), visitedSources)
        assertEquals("Kugou original", selected?.lyrics?.single()?.text)
    }

    @Test
    fun loadFirstUsableAutomaticExternalLyricsContinuesPastUnusableSources() = runTest {
        val visitedSources = mutableListOf<EditableLyricMatchSource>()

        val selected = PlayerLyricsProvider.loadFirstUsableAutomaticExternalLyrics(
            request = automaticLyricRequest(),
            expectedDurationMs = 240_000L,
            expectedTitle = "Signal",
            expectedArtist = "Artist One"
        ) { source ->
            visitedSources += source
            when (source) {
                EditableLyricMatchSource.KUGOU -> listOf(
                    rankedCandidate(
                        id = "low",
                        source = source,
                        confidence = EditableLyricMatchConfidence.LOW,
                        lyrics = "[00:01.00]Low confidence"
                    )
                )
                EditableLyricMatchSource.CLOUD_MUSIC -> listOf(
                    rankedCandidate(
                        id = "broken",
                        source = source,
                        lyrics = "<broken>"
                    )
                )
                EditableLyricMatchSource.QQ_MUSIC -> listOf(
                    rankedCandidate(
                        id = "qq",
                        source = source,
                        lyrics = "[00:01.00]QQ original"
                    )
                )
                else -> error("LRCLIB should not be queried after QQ succeeds")
            }
        }

        assertEquals(EditableLyricMatchSource.QQ_MUSIC, selected?.source)
        assertEquals(
            listOf(
                EditableLyricMatchSource.KUGOU,
                EditableLyricMatchSource.CLOUD_MUSIC,
                EditableLyricMatchSource.QQ_MUSIC
            ),
            visitedSources
        )
        assertEquals("QQ original", selected?.lyrics?.single()?.text)
    }

    @Test
    fun resolveCachedYouTubeExternalLyricMatchRestoresMatchedResult() {
        val song = youtubeSong(name = "Signal")
        val cacheKey = PlayerLyricsProvider.buildYouTubeMusicExternalLyricMatchCacheKey(song)
        val cached = YouTubeMusicLyricsCacheEntry(
            lyrics = listOf(
                LyricEntry(
                    text = "Cached original",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L
                )
            ),
            translatedLyrics = listOf(
                LyricEntry(
                    text = "Cached translation",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L
                )
            ),
            translationLookupComplete = true,
            externalMatchCacheKey = cacheKey,
            externalMatchSource = EditableLyricMatchSource.CLOUD_MUSIC,
            externalMatchDurationDeltaMs = 1_500L
        )

        val resolved = PlayerLyricsProvider.resolveCachedYouTubeExternalLyricMatch(
            cached = cached,
            externalMatchCacheKey = cacheKey
        )

        assertEquals(EditableLyricMatchSource.CLOUD_MUSIC, resolved?.source)
        assertEquals(1_500L, resolved?.durationDeltaMs)
        assertEquals("Cached original", resolved?.lyrics?.single()?.text)
        assertEquals("Cached translation", resolved?.translatedLyrics?.single()?.text)
    }

    @Test
    fun resolveCachedYouTubeExternalLyricMatchRejectsStaleMetadataKey() {
        val originalSong = youtubeSong(name = "Signal")
        val renamedSong = youtubeSong(name = "Different signal")
        val originalCacheKey = PlayerLyricsProvider.buildYouTubeMusicExternalLyricMatchCacheKey(originalSong)
        val renamedCacheKey = PlayerLyricsProvider.buildYouTubeMusicExternalLyricMatchCacheKey(renamedSong)
        val cached = YouTubeMusicLyricsCacheEntry(
            lyrics = listOf(
                LyricEntry(
                    text = "Cached original",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L
                )
            ),
            translationLookupComplete = true,
            externalMatchCacheKey = originalCacheKey,
            externalMatchSource = EditableLyricMatchSource.KUGOU
        )

        assertTrue(originalCacheKey != renamedCacheKey)
        assertNull(
            PlayerLyricsProvider.resolveCachedYouTubeExternalLyricMatch(
                cached = cached,
                externalMatchCacheKey = renamedCacheKey
            )
        )
    }

    @Test
    fun resolveYouTubeMusicTranslationCacheEntryDoesNotAttachOtherSourceTranslation() {
        val cached = YouTubeMusicLyricsCacheEntry(
            lyrics = listOf(
                LyricEntry(
                    text = "Correct original",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L
                )
            )
        )
        val external = DurationMatchedExternalLyrics(
            lyrics = listOf(
                LyricEntry(
                    text = "Other original",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L
                )
            ),
            translatedLyrics = listOf(
                LyricEntry(
                    text = "Wrong translation",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L
                )
            ),
            source = EditableLyricMatchSource.CLOUD_MUSIC,
            durationDeltaMs = 0L
        )

        val resolved = resolveYouTubeMusicTranslationCacheEntry(cached, external)

        assertEquals(cached.lyrics, resolved?.lyrics)
        assertTrue(resolved?.translatedLyrics.isNullOrEmpty())
        assertTrue(resolved?.translationLookupComplete == true)
    }

    @Test
    fun shouldBlockExternalYouTubeMusicTranslationForStoredLyricsOnly() {
        assertFalse(shouldBlockExternalYouTubeMusicTranslation(null))
        assertTrue(shouldBlockExternalYouTubeMusicTranslation(""))
        assertTrue(shouldBlockExternalYouTubeMusicTranslation("[00:01.00]Stored original"))
        assertFalse(
            shouldBlockExternalYouTubeMusicTranslation(
                "[00:00.00]First\n[00:00.00]Second\n[00:00.00]Third"
            )
        )
    }

    private fun automaticLyricRequest(): EditableLyricMatchRequest {
        return EditableLyricMatchRequest(
            keyword = "Signal Artist One",
            trackName = "Signal",
            artistName = "Artist One",
            durationMs = 240_000L,
            sources = setOf(
                EditableLyricMatchSource.KUGOU,
                EditableLyricMatchSource.CLOUD_MUSIC,
                EditableLyricMatchSource.QQ_MUSIC,
                EditableLyricMatchSource.LRCLIB
            )
        )
    }

    private fun rankedCandidate(
        id: String,
        source: EditableLyricMatchSource,
        title: String = "Signal",
        artist: String = "Artist One",
        durationMs: Long = 240_000L,
        lyrics: String,
        score: Int = 120,
        confidence: EditableLyricMatchConfidence = EditableLyricMatchConfidence.HIGH
    ): RankedEditableLyricMatch {
        return RankedEditableLyricMatch(
            candidate = EditableLyricMatchCandidate(
                id = id,
                source = source,
                title = title,
                artist = artist,
                durationMs = durationMs,
                lyrics = lyrics
            ),
            score = score,
            durationDeltaMs = kotlin.math.abs(240_000L - durationMs),
            confidence = confidence
        )
    }

    private fun youtubeSong(name: String): SongItem {
        return SongItem(
            id = 42L,
            name = name,
            artist = "Artist One",
            album = "Album One",
            albumId = 0L,
            durationMs = 240_000L,
            coverUrl = null,
            mediaUri = "https://music.youtube.com/watch?v=video42"
        )
    }
}
