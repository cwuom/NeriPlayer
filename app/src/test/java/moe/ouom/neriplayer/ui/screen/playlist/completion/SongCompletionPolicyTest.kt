package moe.ouom.neriplayer.ui.screen.playlist.completion

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.COVER
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.LYRICS
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.NAMES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongCompletionPolicyTest {
    private val localSong = SongItem(3L, "file", "artist", "album", 0L, 1_000L, null, mediaUri = "file:///music/a.mp3", channelId = ListenTogetherChannels.LOCAL)
    private val serverSong = cloudSong(4L).copy(channelId = ServerSongRef.CHANNEL)
    private val modSong = cloudSong(5L).copy(channelId = ModSongRef.CHANNEL)

    @Test
    fun `each page offers what its songs can use`() {
        assertEquals(null, PlaylistCurationSongs(listOf(video(1), localSong)).onlyKind)
        assertEquals(PlaylistCurationKind.LOCAL_FILES, PlaylistCurationSongs(listOf(localSong)).onlyKind)
        assertEquals(PlaylistCurationKind.ONLINE_SONGS, PlaylistCurationSongs(listOf(cloudSong(1), serverSong)).onlyKind)
        assertEquals(listOf(1L), PlaylistCurationSongs(listOf(cloudSong(1), serverSong, modSong)).online.map { it.id })
        assertTrue(PlaylistCurationSongs(listOf(serverSong, modSong)).isEmpty)
    }

    @Test
    fun `a list without videos falls back to every online song`() {
        assertEquals(SongCompletionScope.ALL_ONLINE, SongCompletionOptions().fitting(listOf(cloudSong(1))).scope)
        assertEquals(SongCompletionScope.BILIBILI, SongCompletionOptions().fitting(listOf(cloudSong(1), video(2))).scope)
    }

    @Test
    fun `only what is missing is looked for`() {
        val options = SongCompletionOptions()
        assertEquals(setOf(NAMES, COVER, LYRICS), wantedParts(video(1), options))
        val toggled = options.copy(parts = options.parts - NAMES + NAMES)
        assertEquals("always in the same order", listOf(NAMES, COVER, LYRICS), wantedParts(video(1), toggled).toList())
        assertEquals(setOf(COVER), wantedParts(video(1).copy(customName = "晴天", matchedLyric = "[00:01.00]a"), options))
        assertEquals(setOf(NAMES, COVER, LYRICS), wantedParts(video(1).copy(customName = "错", customCoverUrl = "c"), options.copy(redo = true)))
        assertEquals("platform titles are already right", setOf(LYRICS), wantedParts(cloudSong(1), options.copy(redo = true)))
        assertEquals(setOf(COVER, LYRICS), wantedParts(cloudSong(1, coverUrl = null), options))
        assertEquals(setOf(COVER), wantedParts(video(1), options.copy(parts = setOf(COVER))))
        assertEquals("a cover put on by the user", setOf(LYRICS), wantedParts(cloudSong(1, coverUrl = null).copy(customCoverUrl = "c"), options))
        assertEquals(setOf(COVER), wantedParts(video(1).copy(customCoverUrl = "c"), options.copy(parts = setOf(COVER), redo = true)))
        assertTrue(wantedParts(video(1).copy(customCoverUrl = "c"), options.copy(parts = setOf(COVER))).isEmpty())
    }

    @Test
    fun `names alone are nothing to do without videos`() {
        val names = SongCompletionOptions(parts = setOf(NAMES))
        assertTrue(names.worksOn(listOf(cloudSong(1), video(2))))
        assertEquals(false, names.worksOn(listOf(cloudSong(1))))
        assertTrue(names.copy(parts = setOf(NAMES, LYRICS)).worksOn(listOf(cloudSong(1))))
        assertEquals(false, SongCompletionOptions().worksOn(emptyList()))
        assertEquals(false, SongCompletionOptions(parts = emptySet()).worksOn(listOf(video(1))))
    }

    @Test
    fun `matching again starts from the title of the video`() {
        val renamed = video(1, "【4K】晴天").copy(originalName = "【4K】晴天", customName = "认错了", customArtist = "别人")
        assertEquals("认错了", completionQuery(renamed, redo = false).title)
        assertEquals("【4K】晴天", completionQuery(renamed, redo = true).title)
        assertEquals("UP1", completionQuery(renamed, redo = true).artist)
        val uploader = renamed.copy(originalName = null, originalArtist = "原来的 UP")
        assertEquals("【4K】晴天" to "原来的 UP", completionQuery(uploader, redo = true).run { title to artist })
        val song = cloudSong(1).copy(originalName = "旧名", customName = "新名")
        assertEquals("only videos have unreliable titles", "新名", completionQuery(song, redo = true).title)
    }

    @Test
    fun `lyrics with their own word timing are left alone`() {
        assertNotNull(ownUntimedLyrics(video(1).copy(matchedLyric = "[00:01.00]line")))
        assertNull(ownUntimedLyrics(video(1).copy(matchedLyric = "[1000,500](1000,500,0)word")))
        assertNull(ownUntimedLyrics(video(1).copy(matchedLyric = "")))
        val fromQQ = video(1).copy(matchedLyric = "[00:01.00]line", matchedLyricSource = MusicPlatform.QQ_MUSIC, matchedSongId = "7")
        assertEquals("7", ownUntimedLyrics(fromQQ)?.sourceSongId)
    }

    @Test
    fun `lyrics found by another length are not trusted without listening`() {
        val item = found(lyrics(timelineFits = false))
        assertEquals(setOf(NAMES, COVER), item.confidentParts())
        assertEquals(setOf(NAMES, COVER, LYRICS), item.copy(timing = SongLyricTiming.Timed(0, "x", null, null, 1, 1)).confidentParts())
    }

    @Test
    fun `a cover is only trusted with the song it belongs to`() {
        val fromLyrics = found(lyrics(coverUrl = "https://q.test/c.jpg")).copy(tracks = listOf(track(coverUrl = null)))
        assertTrue(COVER in fromLyrics.confidentParts())
        val doubtful = lyrics(coverUrl = "https://q.test/c.jpg", confidence = EditableLyricMatchConfidence.MEDIUM)
        assertTrue(fromLyrics.copy(lyrics = listOf(doubtful)).run { COVER in offered && COVER !in confidentParts() })
        val otherSong = found(lyrics()).copy(tracks = listOf(track(confidence = EditableLyricMatchConfidence.MEDIUM)))
        assertEquals(emptySet<SongCompletionPart>(), otherSong.confidentParts())
        assertEquals(setOf(NAMES, COVER), found(lyrics()).copy(timing = SongLyricTiming.NoMatch).confidentParts())
    }

    @Test
    fun `the least certain part decides the label`() {
        val item = found(lyrics(confidence = EditableLyricMatchConfidence.LOW))
        assertEquals(EditableLyricMatchConfidence.LOW, item.shownConfidence())
        assertEquals(EditableLyricMatchConfidence.HIGH, item.copy(timing = SongLyricTiming.Timed(0, "x", null, null, 1, 1)).shownConfidence())
    }

    @Test
    fun `the cover of the lyrics fills in only when it is the same song`() {
        val withoutCover = found(lyrics(coverUrl = "https://q.test/c.jpg")).copy(tracks = listOf(track(coverUrl = null)))
        assertEquals("https://q.test/c.jpg", withoutCover.newCoverUrl)
        val doubtful = lyrics(coverUrl = "https://q.test/c.jpg", confidence = EditableLyricMatchConfidence.LOW)
        assertNull(withoutCover.copy(lyrics = listOf(doubtful)).newCoverUrl)
    }

    @Test
    fun `the lyric sources are asked for lyrics or for a cover the library lacks`() {
        val bare = found(null).copy(tracks = listOf(track(coverUrl = null)))
        assertTrue(bare.copy(wanted = setOf(LYRICS)).looksUpLyrics)
        assertTrue(bare.copy(wanted = setOf(COVER)).looksUpLyrics)
        assertTrue("no song was found yet", bare.copy(wanted = setOf(COVER), tracks = emptyList()).looksUpLyrics)
        assertFalse(bare.copy(wanted = setOf(NAMES)).looksUpLyrics)
        assertFalse("the library has the cover", found(null).copy(wanted = setOf(COVER)).looksUpLyrics)

        val timed = bare.copy(timesOwnLyrics = true)
        assertTrue("its own lyrics stay, the cover is still missing", timed.copy(wanted = setOf(COVER, LYRICS)).looksUpLyrics)
        assertFalse(timed.copy(wanted = setOf(LYRICS)).looksUpLyrics)
    }

    @Test
    fun `a result that changes nothing is not offered`() {
        val same = video(1, "晴天").copy(artist = "周杰伦")
        assertEquals(setOf(COVER), found(null).copy(song = same).offered)
        assertEquals(SongCompletionPhase.NO_MATCH, found(null).copy(song = same, tracks = emptyList()).settled().phase)
    }

    @Test
    fun `stopping only keeps songs that have something to save`() {
        val waiting = found(lyrics()).copy(phase = SongCompletionPhase.WAITING)
        assertEquals(SongCompletionPhase.READY, waiting.interrupted().phase)
        assertEquals(SongCompletionPhase.READY, waiting.copy(phase = SongCompletionPhase.LISTENING).interrupted().phase)
        val nothing = waiting.copy(tracks = emptyList(), lyrics = emptyList())
        assertEquals(SongCompletionPhase.QUEUED, nothing.interrupted().phase)
        assertEquals(SongCompletionPhase.QUEUED, waiting.copy(phase = SongCompletionPhase.SEARCHING).interrupted().phase)
        assertEquals(SongCompletionPhase.COMPLETE, waiting.copy(phase = SongCompletionPhase.COMPLETE).interrupted().phase)
    }

    @Test
    fun `songs in hand come first, finished ones sink and untouched ones stay last`() {
        val busy = SongCompletionPhase.SEARCHING
        val queued = SongCompletionPhase.QUEUED
        val session = SongCompletionSession(
            1, SongCompletionOptions(), SongCompletionStage.ANALYZING,
            items = feed(SongCompletionPhase.READY, busy, SongCompletionPhase.NO_MATCH, busy, queued, queued), recent = listOf("3", "2", "1", "0")
        )
        assertEquals(listOf("3", "1", "2", "0", "4", "5"), session.liveItems().map { it.key })
        assertEquals("songs of another batch are gone", listOf("0"), session.copy(items = session.items.take(1)).liveItems().map { it.key })
    }

    @Test
    fun `songs are sorted into groups while the others are still running`() {
        val unsure = found(null).copy(key = "unsure", tracks = listOf(track(confidence = EditableLyricMatchConfidence.MEDIUM)))
        val items = feed(
            SongCompletionPhase.QUEUED, SongCompletionPhase.SEARCHING, SongCompletionPhase.WAITING, SongCompletionPhase.READY,
            SongCompletionPhase.COMPLETE, SongCompletionPhase.NO_MATCH
        ) + unsure
        val running = SongCompletionSession(1, SongCompletionOptions(), SongCompletionStage.ANALYZING, items)
        assertEquals(listOf(7, 2, 1, 2), SongCompletionFilter.entries.map(running::countIn))
        SongCompletionFilter.entries.forEach { assertEquals(running.countIn(it), running.itemsIn(it).size) }
        assertEquals(listOf("4", "5"), running.itemsIn(SongCompletionFilter.REST).map { it.key })
        // 停下以后，没轮到的也算其余
        val stopped = running.copy(stage = SongCompletionStage.REVIEW)
        assertEquals(listOf("0", "1", "2", "4", "5"), stopped.itemsIn(SongCompletionFilter.REST).map { it.key })
        assertEquals(items, stopped.itemsIn(SongCompletionFilter.ALL))
    }

    @Test
    fun `progress counts what the current step has finished`() {
        val items = feed(SongCompletionPhase.SAVED, SongCompletionPhase.FAILED, SongCompletionPhase.SAVING, SongCompletionPhase.READY)
            .map { it.copy(selected = setOf(COVER)) } + feed(SongCompletionPhase.NO_MATCH).map { it.copy(key = "x") }
        val session = SongCompletionSession(1, SongCompletionOptions(), SongCompletionStage.SAVING, items)
        assertEquals(2 to 4, session.doneCount to session.stepTotal)
        assertEquals(0.5f, session.progress)
        assertEquals(1, session.workingCount)
        assertEquals(4 to 5, session.copy(stage = SongCompletionStage.ANALYZING).let { it.doneCount to it.stepTotal })
        assertEquals(0f, session.copy(items = emptyList()).progress)
    }

    @Test
    fun `an old cover steps aside when there is no new one`() {
        val layers = CoverLayers().apply { show("old") }
        assertFalse(layers.isLeaving(layers.shown.single()))
        layers.show("new")
        assertFalse("the new one covers it", layers.isLeaving(layers.shown.first()))
        layers.show(null)
        assertEquals(listOf(true, false), layers.shown.map(layers::isLeaving))
    }

    @Test
    fun `trying the failed songs again starts counting from zero`() {
        val saved = feed(SongCompletionPhase.SAVED, SongCompletionPhase.SAVED, SongCompletionPhase.SAVED)
        val again = found(null).copy(key = "again", phase = SongCompletionPhase.SAVING, selected = setOf(COVER))
        val session = SongCompletionSession(1, SongCompletionOptions(), SongCompletionStage.SAVING, saved + again)
        assertEquals(0 to 1, session.doneCount to session.stepTotal)

        val finished = session.copy(items = saved + again.copy(phase = SongCompletionPhase.SAVED))
        assertEquals(1f, finished.progress)
        assertEquals("the result counts both rounds", 4, finished.savedCount)
    }

    @Test
    fun `the finished page shows the covers the songs have now`() {
        val saved = found(null).copy(phase = SongCompletionPhase.SAVED)
        val items = listOf(
            saved.copy(selected = setOf(COVER)), saved.copy(selected = setOf(COVER)), saved, saved.copy(phase = SongCompletionPhase.FAILED, song = video(9))
        )
        assertEquals(listOf("https://n.test/晴天.jpg", "https://b.test/1.jpg"), items.finishedCovers())
        assertEquals(5, List(8) { saved.copy(song = video(it.toLong())) }.finishedCovers().size)
    }

    @Test
    fun `an opened row is pushed up only as far as its title`() {
        assertEquals(0, rowOverflow(top = 100, height = 200, viewportEnd = 400))
        assertEquals(50, rowOverflow(top = 250, height = 200, viewportEnd = 400))
        assertEquals("taller than the list", 100, rowOverflow(top = 100, height = 900, viewportEnd = 400))
        assertEquals("already above the edge", 0, rowOverflow(top = -20, height = 900, viewportEnd = 400))
    }

    private fun feed(vararg phases: SongCompletionPhase) =
        phases.mapIndexed { index, phase -> found(null).copy(key = "$index", phase = phase) }

    private fun found(lyrics: moe.ouom.neriplayer.platform.completion.CompletedLyrics?) = SongCompletionItem(
        key = "1", song = video(1), phase = SongCompletionPhase.READY, wanted = setOf(NAMES, COVER, LYRICS),
        tracks = listOf(track()), lyrics = listOfNotNull(lyrics)
    )
}
