package moe.ouom.neriplayer.ui.screen

import android.content.Context
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.data.local.media.LocalLyricsScanMetadata
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
import moe.ouom.neriplayer.ui.component.lyrics.buildAdvancedSyncedLyrics
import moe.ouom.neriplayer.ui.screen.lyrics.hasDisplayableLyricTranslation
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.NowPlayingLyricsLoadRequest
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.NowPlayingLyricsLoadStages
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.buildFastState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import moe.ouom.neriplayer.core.download.DownloadedLyricsBundle

class NowPlayingLyricsFastStageTest {
    private val context = Mockito.mock(Context::class.java)
    private val localSong = SongItem(
        5L, "Local", "Artist", "__local_files__", 0L, 90_000L, null,
        mediaUri = "content://media/audio/5", localFileName = "track.mp3"
    )

    @Test
    fun `original cache hydrates initial and fast frames without requiring a network read`() = runTest {
        val server = localSong.copy(channelId = "subsonic", mediaUri = "neri-server://server/song/id", localFileName = null)
        val cached = listOf(LyricEntry("cached original", 1000, 2000))
        for (value in listOf(cached, emptyList(), null)) {
            val sources = object : FakeNowPlayingLyricsSources() {
                override fun cachedOriginal(song: SongItem) = value
            }
            val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
            val input = request(server)
            val expected = value.orEmpty()
            assertEquals(expected, stages.readInitial(input).state.lyrics)
            assertEquals(expected, stages.readFast(input).state.lyrics)
            assertTrue(stages.readInitial(input.copy(song = null)).state.lyrics.isEmpty())
        }
    }

    @Test
    fun `cached original cannot replace confirmed clear or chosen lyric source`() = runTest {
        var cacheReads = 0
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun cachedOriginal(song: SongItem): List<LyricEntry> {
                cacheReads++
                return listOf(LyricEntry("server cache", 1000, 2000))
            }
        }
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val server = localSong.copy(channelId = "subsonic", mediaUri = "neri-server://server/song/id", localFileName = null)
        for (song in listOf(localSong, server)) {
            for (text in listOf("", "[00:01.00]user edit")) {
                val input = request(song.copy(lyricSyncEdited = true, matchedLyric = text))
                val initial = stages.readInitial(input).state
                assertTrue(initial.lyrics.isEmpty())
                assertNull(initial.rawLyrics)
                assertEquals(text, stages.readFast(input).state.rawLyrics)
            }
        }
        val preferred = PreferredLyricSourceResult(emptyList(), emptyList(), emptyList(), LyricSourcePreference.Kugou)
        val automatic = request(server).copy(cachedPreferredLyrics = preferred)
        assertEquals(LyricSourcePreference.Kugou, stages.readInitial(automatic).state.preferredSource)
        assertTrue(stages.readFast(automatic).state.lyrics.isEmpty())
        val explicit = automatic.copy(defaultLyricSource = LyricSourcePreference.Kugou)
        assertTrue(stages.readInitial(explicit).state.lyrics.isEmpty())
        assertEquals(0, cacheReads)
    }

    @Test
    fun `server original cache retains translated edit while initial frame defers parsing`() = runTest {
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun cachedOriginal(song: SongItem) = listOf(LyricEntry("cached original", 1000, 2000))
        }
        val server = localSong.copy(channelId = "subsonic", mediaUri = "neri-server://server/song/id",
            localFileName = null, lyricSyncEdited = true, matchedTranslatedLyric = "[00:01.00]user translation")
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val input = request(server)
        val initial = stages.readInitial(input).state
        assertTrue(initial.lyrics.isEmpty())
        assertTrue(initial.translatedLyrics.isEmpty())
        val fast = stages.readFast(input).state
        assertEquals("cached original", fast.lyrics.single().text)
        assertEquals("user translation", fast.translatedLyrics.single().text)
    }

    @Test
    fun `romanization saved without timestamps shows on edited and cached originals`() = runTest {
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun cachedOriginal(song: SongItem) = listOf(LyricEntry("青い空", 3000, 4000))
        }
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val edited = localSong.copy(lyricSyncEdited = true, matchedRomanizedLyric = "aoi sora")
        val local = stages.readFast(request(edited.copy(matchedLyric = "[00:01.00]青い空"))).state
        assertEquals(listOf("aoi sora" to 1000L), local.phoneticLyrics.map { it.text to it.startTimeMs })
        val server = edited.copy(channelId = "subsonic", mediaUri = "neri-server://server/song/id", localFileName = null)
        val unedited = server.copy(lyricSyncEdited = null, matchedRomanizedLyric = null, originalRomanizedLyric = "aoi sora")
        for (song in listOf(server, unedited)) {
            val cached = stages.readFast(request(song)).state
            assertEquals(listOf("aoi sora" to 3000L), cached.phoneticLyrics.map { it.text to it.startTimeMs })
        }
    }

    @Test
    fun `confirmed edits overlay stale preferred local and downloaded first frames per variant`() = runTest {
        val preferred = PreferredLyricSourceResult(
            listOf(LyricEntry("preferred original", 1000, 2000)),
            listOf(LyricEntry("preferred translation", 1000, 2000)),
            listOf(LyricEntry("preferred romanized", 1000, 2000)), LyricSourcePreference.Kugou
        )
        for (managed in listOf(false, true)) {
            val sources = object : FakeNowPlayingLyricsSources() {
                override fun hasManagedDownload(song: SongItem) = managed
                override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean) =
                    LocalLyricsScanMetadata("local old", "local translation", "local romanized")
                override fun fastDownloaded(context: Context, song: SongItem) =
                    DownloadedLyricsBundle("download old", "download translation", "download romanized")
            }
            val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
            val base = localSong.copy(lyricSyncEdited = true, lyricSyncRevision = 20)
            val edits = listOf(
                base.copy(matchedLyric = "[00:01.00]edited", matchedTranslatedLyric = "[00:01.00]edited translation",
                    matchedRomanizedLyric = "[00:01.00]edited romanized"),
                base.copy(matchedTranslatedLyric = "[00:01.00]edited translation"),
                base.copy(matchedRomanizedLyric = "[00:01.00]edited romanized"),
                base.copy(matchedLyric = "", matchedTranslatedLyric = "", matchedRomanizedLyric = "")
            )
            for (edited in edits) {
                val input = request(edited).copy(cachedPreferredLyrics = preferred, defaultLyricSource = LyricSourcePreference.Kugou)
                val initial = stages.readInitial(input).state
                assertTrue(initial.lyrics.isEmpty())
                assertTrue(initial.translatedLyrics.isEmpty())
                assertTrue(initial.phoneticLyrics.isEmpty())
                val state = stages.readFast(input).state
                assertEquals(edited.matchedLyric, state.rawLyrics)
                assertEquals(edited.matchedTranslatedLyric, state.rawTranslatedLyrics)
                assertEquals(edited.matchedRomanizedLyric, state.rawPhoneticLyrics)
                assertEquals(edited.matchedLyric?.substringAfter(']') ?: "preferred original",
                    state.lyrics.firstOrNull()?.text.orEmpty())
                assertEquals(edited.matchedTranslatedLyric?.substringAfter(']') ?: "preferred translation",
                    state.translatedLyrics.firstOrNull()?.text.orEmpty())
                assertEquals(edited.matchedRomanizedLyric?.substringAfter(']') ?: "preferred romanized",
                    state.phoneticLyrics.firstOrNull()?.text.orEmpty())
            }
        }
    }

    @Test
    fun `word timing keeps bilingual rows when import found no separate translation`() = runTest {
        val raw = "[00:01.00]あさ\n[00:01.00]早晨\n[00:04.00]よる\n[00:04.00]夜晚"
        val input = request(localSong.copy(matchedLyric = raw, originalTranslatedLyric = ""))
        val alignment = LyricAlignment(
            listOf(
                AlignedLyricLine(0, intArrayOf(1, 2), intArrayOf(1200, 1500), intArrayOf(1500, 1800), true),
                AlignedLyricLine(2, intArrayOf(1, 2), intArrayOf(4500, 4800), intArrayOf(4800, 5100), true)
            ), offsetMs = 0, timed = true
        )
        for (managed in listOf(false, true)) {
            val sources = object : FakeNowPlayingLyricsSources() {
                override fun hasManagedDownload(song: SongItem) = managed
                override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean) =
                    LocalLyricsScanMetadata(raw, song.originalTranslatedLyric, null)
                override fun fastDownloaded(context: Context, song: SongItem) =
                    DownloadedLyricsBundle(raw, song.originalTranslatedLyric, null)
            }
            val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
            val fast = stages.readFast(input)
            for (source in listOf(fast.state, stages.readBackground(input, fast))) {
                val timed = source.withWordTimes(applyLyricAlignment(source.lyrics, alignment, 0L))
                val displayed = buildAdvancedSyncedLyrics(
                    timed.rawLyrics, timed.rawTranslatedLyrics, timed.lyrics, timed.translatedLyrics
                )
                val lines = displayed.lines.filterIsInstance<KaraokeLine.MainKaraokeLine>()
                assertEquals(listOf("早晨", "夜晚"), lines.map { it.translation })
                assertEquals(listOf(1200, 4500), displayed.lines.map { it.start })
                assertTrue(hasDisplayableLyricTranslation(timed.rawTranslatedLyrics, timed.translatedLyrics, timed.lyrics))
                assertEquals(listOf("早晨", "夜晚"), timed.plainLyrics.map { it.translation })
            }
        }
    }

    @Test
    fun `empty translation sidecars and edits still override an absent local translation`() {
        val song = localSong.copy(originalTranslatedLyric = "")
        val local = LocalLyricsScanMetadata(null, "", null, hasTranslatedSidecar = true)
        val downloaded = DownloadedLyricsBundle(null, "", null, hasTranslatedSidecar = true)
        assertNull(buildFastState(song, false, null, null).rawTranslatedLyrics)
        assertEquals("", buildFastState(song, false, local, null).rawTranslatedLyrics)
        assertEquals("", buildFastState(song, true, null, downloaded).rawTranslatedLyrics)
        val cleared = song.copy(matchedTranslatedLyric = "")
        assertEquals("", buildFastState(cleared, false, null, null).rawTranslatedLyrics)
        assertEquals("", buildFastState(cleared.copy(lyricSyncEdited = true), false, null, null).rawTranslatedLyrics)
        val remote = SongItem(7L, "Remote", "Artist", "Album", 1L, 60_000L, null, originalTranslatedLyric = "")
        assertEquals("", buildFastState(remote, false, null, null).rawTranslatedLyrics)
    }

    @Test
    fun `local fast stage avoids embedded scan then background completes unresolved scan`() = runTest {
        val includesEmbedded = mutableListOf<Boolean>()
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean): LocalLyricsScanMetadata {
                includesEmbedded += includeEmbedded
                return if (includeEmbedded) {
                    LocalLyricsScanMetadata(
                        lyric = "[00:03.00]embedded", translatedLyric = null,
                        romanizedLyric = null, sourceResolved = true
                    )
                } else {
                    LocalLyricsScanMetadata(
                        lyric = "[00:01.00]stored", translatedLyric = null,
                        romanizedLyric = null, sourceResolved = false
                    )
                }
            }
        }
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val fast = stages.readFast(request(localSong))
        assertEquals(listOf(false), includesEmbedded)
        assertEquals("stored", fast.state.lyrics.single().text)

        val full = stages.readBackground(request(localSong), fast)
        assertEquals(listOf(false, true), includesEmbedded)
        assertEquals("embedded", full.lyrics.single().text)
    }

    @Test
    fun `managed download bypasses ordinary local probe and backfills partial index`() = runTest {
        var scheduled = 0
        var fullReads = 0
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun hasManagedDownload(song: SongItem) = true
            override fun scheduleManagedRefresh(context: Context) { scheduled++ }
            override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean): LocalLyricsScanMetadata {
                error("ordinary local probe must not run")
            }
            override fun fastDownloaded(context: Context, song: SongItem) =
                DownloadedLyricsBundle(
                    lyric = "[00:01.00]indexed", translatedLyric = null,
                    romanizedLyric = null, hasOriginalSidecar = true
                )
            override fun downloaded(context: Context, song: SongItem): DownloadedLyricsBundle {
                fullReads++
                return DownloadedLyricsBundle(
                    lyric = "[00:01.00]complete",
                    translatedLyric = "[00:01.00]translation",
                    romanizedLyric = "[00:01.00]phonetic",
                    hasOriginalSidecar = true,
                    hasTranslatedSidecar = true,
                    hasRomanizedSidecar = true
                )
            }
        }
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val fast = stages.readFast(request(localSong))
        assertTrue(fast.isManagedLocalDownload)
        assertTrue(fast.canReadManagedDownloadLyrics)
        assertEquals(1, scheduled)
        assertEquals("indexed", fast.state.lyrics.single().text)

        val full = stages.readBackground(request(localSong), fast)
        assertEquals(1, fullReads)
        assertEquals("complete", full.lyrics.single().text)
        assertEquals("translation", full.translatedLyrics.single().text)
    }

    @Test
    fun `fast source failure retains song snapshot`() = runTest {
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean): LocalLyricsScanMetadata {
                error("provider unavailable")
            }
        }
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val fast = stages.readFast(request(localSong.copy(matchedLyric = "[00:02.00]snapshot")))
        assertFalse(fast.isManagedLocalDownload)
        assertEquals("snapshot", fast.state.lyrics.single().text)
    }

    @Test
    fun `resolved local sidecar is reused without embedded rescan`() = runTest {
        val includesEmbedded = mutableListOf<Boolean>()
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean): LocalLyricsScanMetadata {
                includesEmbedded += includeEmbedded
                return LocalLyricsScanMetadata(
                    lyric = "[00:01.00]sidecar", translatedLyric = null, romanizedLyric = null,
                    hasOriginalSidecar = true, sourceResolved = true
                )
            }
        }
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val request = request(localSong)
        val fast = stages.readFast(request)
        val background = stages.readBackground(request, fast)
        assertEquals(listOf(false), includesEmbedded)
        assertEquals("sidecar", background.lyrics.single().text)
    }

    @Test
    fun `failed downloaded backfill keeps indexed sidecar`() = runTest {
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun hasManagedDownload(song: SongItem) = true
            override fun fastDownloaded(context: Context, song: SongItem) =
                DownloadedLyricsBundle(
                    lyric = "[00:01.00]indexed", translatedLyric = null, romanizedLyric = null,
                    hasOriginalSidecar = true
                )
            override fun downloaded(context: Context, song: SongItem): DownloadedLyricsBundle {
                error("provider unavailable")
            }
        }
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val request = request(localSong)
        val fast = stages.readFast(request)
        val background = stages.readBackground(request, fast)
        assertEquals("indexed", background.lyrics.single().text)
    }

    @Test
    fun `local and downloaded originals clear the previous subtitle origin`() = runTest {
        for (managed in listOf(false, true)) {
            var subtitleOrigin = true
            val sources = object : FakeNowPlayingLyricsSources() {
                override fun hasManagedDownload(song: SongItem) = managed
                override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean) =
                    LocalLyricsScanMetadata("[00:01.00]sidecar", null, null)
                override fun fastDownloaded(context: Context, song: SongItem) =
                    DownloadedLyricsBundle("[00:01.00]sidecar", null, null)
                override fun clearBiliCcSubtitleLyricsOrigin(song: SongItem) {
                    assertEquals(localSong, song)
                    subtitleOrigin = false
                }
            }
            val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
            val fast = stages.readFast(request(localSong))

            assertEquals("sidecar", fast.state.lyrics.single().text)
            assertFalse(subtitleOrigin)
        }
    }

    @Test
    fun `blank or translation only sidecars preserve the previous subtitle origin`() = runTest {
        for (managed in listOf(false, true)) {
            for (original in listOf(null, "", " \n")) {
                var subtitleOrigin = true
                val sources = object : FakeNowPlayingLyricsSources() {
                    override fun hasManagedDownload(song: SongItem) = managed
                    override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean) =
                        LocalLyricsScanMetadata(original, "[00:01.00]translation", null)
                    override fun fastDownloaded(context: Context, song: SongItem) =
                        DownloadedLyricsBundle(original, "[00:01.00]translation", null)
                    override fun clearBiliCcSubtitleLyricsOrigin(song: SongItem) {
                        subtitleOrigin = false
                    }
                }
                val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
                val fast = stages.readFast(request(localSong))

                assertEquals("translation", fast.state.translatedLyrics.single().text)
                assertTrue(subtitleOrigin)
            }
        }
    }

    @Test
    fun `preferred cache keeps priority while a sidecar invalidates subtitle origin`() = runTest {
        var subtitleOrigin = true
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun inspectLocal(context: Context, song: SongItem, includeEmbedded: Boolean) =
                LocalLyricsScanMetadata("[00:01.00]sidecar", null, null)
            override fun clearBiliCcSubtitleLyricsOrigin(song: SongItem) {
                subtitleOrigin = false
            }
        }
        val preferred = PreferredLyricSourceResult(
            lyrics = listOf(LyricEntry("preferred", 1000, 2000)),
            source = LyricSourcePreference.Kugou
        )
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val fast = stages.readFast(request(localSong).copy(cachedPreferredLyrics = preferred))

        assertEquals("preferred", fast.state.lyrics.single().text)
        assertEquals(LyricSourcePreference.Kugou, fast.state.preferredSource)
        assertFalse(subtitleOrigin)
    }

    @Test
    fun `empty song keeps fast lyrics empty without changing subtitle origin`() = runTest {
        val sources = object : FakeNowPlayingLyricsSources() {
            override fun clearBiliCcSubtitleLyricsOrigin(song: SongItem) {
                error("there is no song whose origin could change")
            }
        }
        val stages = NowPlayingLyricsLoadStages(sources, StandardTestDispatcher(testScheduler))
        val fast = stages.readFast(request(localSong).copy(song = null))

        assertTrue(fast.state.lyrics.isEmpty())
        assertTrue(fast.state.translatedLyrics.isEmpty())
        assertFalse(fast.isManagedLocalDownload)
        assertFalse(fast.canReadManagedDownloadLyrics)
    }

    private fun request(song: SongItem) = NowPlayingLyricsLoadRequest(
        context, song, null, true, LyricSourcePreference.Automatic, null
    )
}
