package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.lyrics.output.PlayingLyricLine
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.runtime.ModHooks
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackHooksTest {
    private val song = SongItem(1L, "Song (Official Video)", "Artist - Topic", "Album", 1L, 200_000L, "https://a.test/1.jpg")
    private val queue = mutableListOf(song)
    private val names = mutableListOf<String>()
    private var asked = 0
    private val corrections = SongCorrections(
        ask = { asked++; names += it.name; it.copy(name = it.name.substringBefore(" ("), artist = it.artist.removeSuffix(" - Topic")) },
        apply = { from, wanted -> queue.replaceAll { if (it == from) wanted.also { shown -> SongLabels.remember(from, shown) } else it } }
    )

    /** 歌单刚读出来就点了收藏，也要告诉模组 */
    @Test
    fun aFavoriteRightAfterTheListsWereReadIsReported() = runTest {
        val other = song.copy(id = 2L, name = "Other")
        val lists = listOf(LocalPlaylist(id = 1L, name = "a", songs = mutableListOf()))
        val playlists = MutableStateFlow(PlaylistSnapshot(emptyList(), emptyList()))
        val reported = mutableListOf<Pair<String, Boolean>>()
        backgroundScope.launch { reportFavoriteChanges(playlists.favorites()) { song, favorite -> reported += song.name to favorite } }
        runCurrent()
        playlists.value = PlaylistSnapshot(lists, listOf(song))
        runCurrent()
        playlists.value = PlaylistSnapshot(lists, listOf(song, other))
        advanceTimeBy(5_000)
        assertEquals("what was there when they were read is no news", listOf("Other" to true), reported)
        playlists.value = PlaylistSnapshot(lists, listOf(other))
        advanceTimeBy(5_000)
        assertEquals(song.name to false, reported.last())
    }

    @Test
    fun wordsAreCutFromTheLineAndUseTheTimeOfTheSong() {
        val entry = LyricEntry(
            "你好 world", 1_000L, 3_000L, words = listOf(WordTiming(1_000L, 1_500L, 1), WordTiming(1_500L, 2_000L, 2), WordTiming(2_000L, 3_000L, 9))
        )
        val line = sungLine(PlayingLyricLine("a", 4, entry, "hello world", 200L, 900L), "a")

        assertEquals(listOf("你", "好 ", "world"), line.words.map { it.text })
        assertEquals(listOf(800L, 1_300L, 1_800L), line.words.map { it.startMs })
        assertEquals(800L to 2_800L, line.startMs to line.endMs)
        assertEquals(4, line.index)
        for (silent in listOf(sungLine(null, "a"), sungLine(PlayingLyricLine("a", 4, entry, null, 0L, 0L), "b"))) {
            assertEquals(-1, silent.index)
            assertTrue(silent.text.isEmpty() && silent.words.isEmpty())
        }
    }

    @Test
    fun whatAModShowedIsTakenBackWhenItLeaves() = runTest {
        fun mod(id: String, sha256: String = "1") = InstalledMod(ModManifest(id, ModKind.Neri, id), sha256, enabled = true)
        val installed = MutableStateFlow(listOf(mod("a"), mod("b"), mod("quiet")))
        val hooks = mock(ModHooks::class.java)
        `when`(hooks.listeners(ModHook.NotificationText)).thenAnswer { installed.value.map { it.id } - "quiet" }
        val manager = mock(ModManager::class.java)
        `when`(manager.mods).thenReturn(installed)
        `when`(manager.hooks).thenReturn(hooks)
        val steps = mutableListOf<String>()
        val job = launch {
            manager.whileAnswered(ModHook.NotificationText) {
                steps += "ask"
                try {
                    awaitCancellation()
                } finally {
                    steps += "clear"
                }
            }
        }
        fun changed(vararg mods: InstalledMod): List<String> {
            steps.clear()
            installed.value = mods.toList()
            runCurrent()
            return steps.toList()
        }

        runCurrent()
        assertEquals(listOf("ask"), steps)
        assertEquals("a mod that does not answer", emptyList<String>(), changed(mod("a"), mod("b")))
        assertEquals("one of two was switched off", listOf("clear", "ask"), changed(mod("b")))
        assertEquals("a new version", listOf("clear", "ask"), changed(mod("b", sha256 = "2")))
        assertEquals("nobody is left", listOf("clear"), changed(mod("quiet")))
        job.cancel()
    }

    @Test
    fun onlySongsThatCameOrWentCountAsFavorites() {
        fun song(id: Long, name: String = "$id") = SongItem(id, name, "", "", 0, 1_000, null)
        val changes = favoriteChanges(listOf(song(1), song(2)), listOf(song(3), song(2, "renamed")))
        assertEquals(listOf(3L to true, 1L to false), changes.map { (song, favorite) -> song.id to favorite })
        assertTrue("a new order is no change", favoriteChanges(listOf(song(1), song(2)), listOf(song(2), song(1))).isEmpty())
    }

    @Test
    fun anotherQueueStartingWithTheSameSongIsAskedAboutAgain() = runTest {
        val songs = MutableSharedFlow<SongItem>()
        val commands = MutableSharedFlow<PlaybackCommand>()
        val starts = mutableListOf<SongItem>()
        val following = launch { queueStarts(songs, commands).collect(starts::add) }
        runCurrent()
        val other = song.copy(id = 2L)
        songs.emit(song)
        commands.emit(PlaybackCommand("PLAY_PLAYLIST", PlaybackCommandSource.LOCAL, queue = listOf(other, song), currentIndex = 1))
        commands.emit(PlaybackCommand("PAUSE", PlaybackCommandSource.LOCAL, queue = listOf(other), currentIndex = 0))
        commands.emit(PlaybackCommand("PLAY_PLAYLIST", PlaybackCommandSource.LOCAL))
        runCurrent()
        assertEquals(listOf(song, song), starts)
        following.cancel()
    }

    @Test
    fun aQueueThatStartsWithTheSameSongGetsItsNamesCorrectedAgain() = runTest {
        val songs = MutableSharedFlow<SongItem>()
        val commands = MutableSharedFlow<PlaybackCommand>()
        val next = song.copy(id = 2L)
        val following = launch { corrections.follow(queueStarts(songs, commands), { delay(5) }) { next } }
        runCurrent()
        suspend fun start() = commands.emit(PlaybackCommand("PLAY_PLAYLIST", PlaybackCommandSource.LOCAL, queue = listOf(song), currentIndex = 0))
        songs.emit(song)
        start()
        advanceUntilIdle()
        assertEquals("Song", queue.single().name)
        assertEquals("this song once and the next one once", 2, asked)

        queue[0] = song
        start()
        advanceUntilIdle()
        assertEquals("the playlist brought the original back", "Song", queue.single().name)
        assertEquals("the answer is still known", 2, asked)
        following.cancel()
    }

    @Test
    fun aGuessedClimaxIsNotHandedOut() {
        val source = InsightSource.entries.first()
        val chorus = TrackChorus(ChorusSpan(60_000L, 80_000L), listOf(ChorusSpan(20_000L, 30_000L)), source)
        val mood = TrackMood(listOf(MoodShare(MusicMood.Calm, 1f)), listOf("民谣"), 92, source)

        val both = analysisOf(TrackInsight(chorus, mood))
        assertEquals(listOf(20_000L, 60_000L), both?.climaxes?.map { it.startMs })
        assertEquals(92, both?.bpm)
        assertEquals("calm", both?.moods?.single()?.name)
        assertEquals(listOf("民谣"), both?.tags)
        assertEquals(emptyList<Long>(), analysisOf(TrackInsight(chorus.copy(tentative = true), mood))?.climaxes?.map { it.startMs })
        assertNull(analysisOf(TrackInsight(chorus.copy(tentative = true), null)))
    }

    @Test
    fun aCorrectedSongIsAskedAboutOnceAndItsOriginalIsKept() = runTest {
        corrections.correct(queue.single())
        assertEquals("Song", queue.single().name)
        assertEquals(song, SongLabels.original(queue.single()))
        corrections.correct(queue.single())
        // 队列重新从歌单里载入过，名字又变回去了
        queue[0] = song
        corrections.correct(queue.single())
        assertEquals("Artist", queue.single().artist)
        assertEquals(1, asked)

        val renamed = song.copy(name = "Another (Live)")
        queue[0] = renamed
        corrections.correct(renamed)
        assertEquals("the song itself has changed", "Another", queue.single().name)
        assertEquals(2, asked)
    }

    @Test
    fun aSongForgottenAfterManyOthersIsStillAskedAboutByItsOwnName() = runTest {
        corrections.correct(queue.single())
        val corrected = queue.single()
        repeat(400) { corrections.correct(song.copy(id = 1_000L + it)) }
        names.clear()
        corrections.correct(corrected)
        assertEquals(listOf(song.name), names)
        assertEquals(song, SongLabels.original(queue.single()))
    }

    @Test
    fun aNameFromAListStaysWhenThereIsNothingToCorrect() = runTest {
        val plain = song.copy(id = 2L, name = "Plain", artist = "Artist")
        val fromList = plain.copy(name = "1. Plain").also { SongLabels.remember(plain, it) }
        queue[0] = fromList
        corrections.correct(fromList)
        assertEquals(fromList, queue.single())
    }

    @Test
    fun onlyWhatWasCorrectedHereIsTakenBack() = runTest {
        fun taken() = queue.map(corrections::before)
        // 列表里被别的模组改过名字的歌，这里只在它的基础上换掉名字
        val fromList = song.copy(name = "1. Song").also { SongLabels.remember(song, it) }
        val other = song.copy(id = 2L, name = "2. Other").also { SongLabels.remember(song.copy(id = 2L), it) }
        queue[0] = fromList
        queue += other
        corrections.correct(fromList)
        assertEquals("Song", queue.first().name)
        assertEquals(listOf(fromList, other), taken())
        assertEquals("what is saved stays the same", song, SongLabels.original(taken().first()))

        queue[0] = song
        corrections.correct(song)
        val edited = SongLabels.edited(queue.first(), queue.first().copy(artist = "Mine"))
        queue[0] = edited
        assertEquals("the edit of the user stays", song.name to "Mine", taken().first().let { it.name to it.artist })
        queue[0] = song
        assertSame("a list that was loaded again needs nothing", song, taken().first())
    }

    @Test
    fun onlyTheQueueAModStartedIsRecognised() {
        val started = StartedQueue()
        val songs = List(3) { song.copy(id = it.toLong()) }
        started.mark(songs)
        assertTrue("shuffled, but the same songs", started.take(songs.reversed()))
        assertFalse("the user tapped the same playlist afterwards", started.take(songs))
        started.mark(songs)
        assertFalse(started.take(songs.take(1)))
        assertFalse("another queue came first", started.take(songs))
        started.mark(songs)
        started.forget()
        assertFalse(started.take(songs))
    }
}
