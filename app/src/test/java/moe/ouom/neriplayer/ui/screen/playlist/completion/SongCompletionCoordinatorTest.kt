package moe.ouom.neriplayer.ui.screen.playlist.completion

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.COVER
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.LYRICS
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart.NAMES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SongCompletionCoordinatorTest {
    private val everything = setOf(NAMES, COVER, LYRICS)

    @Test
    fun `videos are matched and nothing is written before the user confirms`() = runTest {
        val ports = FakePorts()
        val coordinator = coordinator(ports)

        assertTrue(coordinator.start(listOf(video(1), video(1), cloudSong(2)), SongCompletionOptions()))
        advanceUntilIdle()

        val session = coordinator.session.value!!
        assertEquals(SongCompletionStage.REVIEW, session.stage)
        assertEquals(everything, session.items.single().selected)
        assertTrue(ports.written.isEmpty())

        assertTrue(coordinator.save())
        advanceUntilIdle()

        val (id, completion) = ports.written.single()
        assertEquals(1L, id)
        assertEquals("晴天", completion.title)
        assertEquals("周杰伦", completion.artist)
        assertEquals("https://n.test/晴天.jpg", completion.coverUrl)
        assertEquals("[00:01.00]晴天", completion.lyrics?.text)
        assertEquals(1 to 0, ports.finished)
        assertEquals(SongCompletionStage.FINISHED, coordinator.session.value?.stage)
    }

    @Test
    fun `an uncertain match is offered but not selected`() = runTest {
        val coordinator = coordinator(FakePorts(tracks = { listOf(track(confidence = EditableLyricMatchConfidence.MEDIUM)) }))
        coordinator.start(listOf(video(1)), SongCompletionOptions())
        advanceUntilIdle()

        val item = coordinator.item(1)
        assertEquals(everything, item.offered)
        assertEquals(emptySet<SongCompletionPart>(), item.selected)
        assertTrue(item.matches(SongCompletionFilter.ATTENTION))
        assertFalse("nothing is selected", coordinator.save())
    }

    @Test
    fun `lyrics that match the singing win over the first result`() = runTest {
        val timed = SongLyricTiming.Timed(1, "[1000,500](1000,500,0)唱", "[00:01.00]sing", null, 9, 10)
        val ports = FakePorts(lyrics = { listOf(lyrics("[00:01.00]别的歌"), lyrics("[00:01.00]唱")) }, timing = { timed }, listens = true)
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1)), SongCompletionOptions(timeWords = true))
        advanceUntilIdle()

        val item = coordinator.item(1)
        assertEquals(1, item.lyricIndex)
        assertEquals(timed.lyrics, item.newLyrics?.text)
        assertEquals("[00:01.00]sing", item.newLyrics?.translation)
        assertTrue(LYRICS in item.selected)

        // 换回第一份时用的是它原来的全文
        coordinator.chooseLyrics(item.key, 0)
        assertEquals("[00:01.00]别的歌", coordinator.item(1).newLyrics?.text)
    }

    @Test
    fun `lyrics that do not match the singing are left for the user`() = runTest {
        val coordinator = coordinator(FakePorts(timing = { SongLyricTiming.NoMatch }, listens = true))
        coordinator.start(listOf(video(1)), SongCompletionOptions(timeWords = true))
        advanceUntilIdle()

        assertEquals(setOf(NAMES, COVER), coordinator.item(1).selected)
        assertTrue(LYRICS in coordinator.item(1).offered)
    }

    @Test
    fun `one song is listened to while the others wait, and stopping keeps what was found`() = runTest {
        val ports = FakePorts(listens = true).apply { hearing = CompletableDeferred() }
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1), video(2)), SongCompletionOptions(timeWords = true, parallelism = 1))
        runCurrent()
        assertEquals(SongCompletionPhase.LISTENING, coordinator.item(1).phase)
        assertEquals(SongCompletionPhase.WAITING, coordinator.item(2).phase)
        assertEquals("a waiting song is not finished yet", 0, coordinator.session.value?.analyzedCount)

        coordinator.cancel()
        advanceUntilIdle()
        assertEquals(listOf(1L), ports.listened)
        assertEquals(SongCompletionStage.REVIEW, coordinator.session.value?.stage)
        listOf(1L, 2L).forEach { assertEquals(everything, coordinator.item(it).selected) }
    }

    @Test
    fun `the number of songs at once can be changed on the way`() = runTest {
        val ports = FakePorts().apply { gate = CompletableDeferred() }
        val coordinator = coordinator(ports)
        val songs = (1L..5L).map { video(it) }
        coordinator.start(songs, SongCompletionOptions(parallelism = 2))
        runCurrent()
        assertEquals(2, coordinator.session.value?.workingCount)

        coordinator.setParallelism(4)
        runCurrent()
        assertEquals(4, coordinator.session.value?.workingCount)
        assertEquals("kept for the next time", 4, coordinator.lastOptions().parallelism)

        coordinator.setParallelism(1)
        runCurrent()
        assertEquals("songs in hand are not interrupted", 4, coordinator.session.value?.workingCount)
        ports.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(5, coordinator.session.value?.count(SongCompletionPhase.READY))
    }

    @Test
    fun `fewer songs at once lets the ones in hand finish first`() = runTest {
        val limit = MutableStateFlow(2)
        val lanes = SongCompletionLanes(limit)
        val gates = List(4) { CompletableDeferred<Unit>() }
        val started = mutableListOf<Int>()
        gates.forEachIndexed { index, gate -> launch { lanes.pass { started += index; gate.await() } } }
        runCurrent()
        assertEquals(listOf(0, 1), started)

        limit.value = 1
        gates[0].complete(Unit)
        runCurrent()
        assertEquals("one is still running", listOf(0, 1), started)
        gates[1].complete(Unit)
        runCurrent()
        assertEquals(listOf(0, 1, 2), started)
        gates.forEach { it.complete(Unit) }
    }

    @Test
    fun `the order of the songs and the chosen group belong to the batch`() = runTest {
        val ports = FakePorts().apply { gate = CompletableDeferred() }
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1), video(2), video(3)), SongCompletionOptions(parallelism = 1))
        ports.gate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(3L, 2L, 1L), coordinator.session.value!!.run { recent.map { key -> items.single { it.key == key }.song.id } })

        coordinator.show(SongCompletionFilter.READY)
        ports.gate = CompletableDeferred()
        coordinator.save()
        runCurrent()
        assertEquals("saving starts a new order", (1L..3L).map { coordinator.item(it).key }, coordinator.session.value?.recent)
        assertEquals(SongCompletionFilter.READY, coordinator.session.value?.filter)
        ports.gate!!.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `without the model nothing is listened to`() = runTest {
        val ports = FakePorts(listens = false)
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1)), SongCompletionOptions(timeWords = true))
        advanceUntilIdle()

        assertTrue(ports.listened.isEmpty())
        assertTrue(LYRICS in coordinator.item(1).selected)
    }

    @Test
    fun `a finished song only gets word timing for the lyrics it already has`() = runTest {
        val finished = video(1).copy(customName = "晴天", customArtist = "周杰伦", customCoverUrl = "c", matchedLyric = "[00:01.00]mine")
        val ports = FakePorts(
            timing = { SongLyricTiming.Timed(0, "[1000,500](1000,500,0)mine", null, null, 1, 1) }, listens = true, saved = { finished }
        )
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1)), SongCompletionOptions(timeWords = true))
        advanceUntilIdle()

        assertTrue("nothing to look up", ports.queries.isEmpty())
        assertEquals(setOf(LYRICS), coordinator.item(1).selected)

        coordinator.dismiss()
        coordinator.start(listOf(video(1)), SongCompletionOptions(timeWords = false))
        advanceUntilIdle()
        assertEquals(SongCompletionPhase.COMPLETE, coordinator.item(1).phase)
    }

    @Test
    fun `timing the lyrics a song already has still looks for its missing cover`() = runTest {
        val covers = mapOf("晴天" to "https://l.test/a.jpg", "七里香" to "https://l.test/b.jpg")
        val ports = FakePorts(
            tracks = { listOf(track(coverUrl = null), track("七里香", coverUrl = null)) },
            lyrics = {
                listOf(
                    lyrics("[00:01.00]wrong", EditableLyricMatchConfidence.LOW, coverUrl = "https://l.test/wrong.jpg"),
                    lyrics("[00:01.00]other", coverUrl = covers[it.title])
                )
            },
            timing = { SongLyricTiming.Timed(0, "[1000,500](1000,500,0)mine", null, null, 1, 1) }, listens = true
        )
        val song = cloudSong(1, coverUrl = null).copy(matchedLyric = "[00:01.00]mine")
        val coordinator = coordinator(ports)
        coordinator.start(listOf(song), SongCompletionOptions(scope = SongCompletionScope.ALL_ONLINE, timeWords = true))
        advanceUntilIdle()

        assertEquals(setOf(COVER, LYRICS), coordinator.item(1).selected)
        assertEquals("https://l.test/a.jpg", coordinator.item(1).completion().coverUrl)
        assertEquals("[1000,500](1000,500,0)mine", coordinator.item(1).completion().lyrics?.text)

        coordinator.chooseTrack(coordinator.item(1).key, 1)
        assertNull("the cover belonged to the other song", coordinator.item(1).newCoverUrl)
        advanceUntilIdle()
        assertEquals("https://l.test/b.jpg", coordinator.item(1).completion().coverUrl)
        assertEquals("[1000,500](1000,500,0)mine", coordinator.item(1).completion().lyrics?.text)
        assertEquals("the lyrics are the same, so once is enough", listOf(1L), ports.listened)
    }

    @Test
    fun `choosing another song also replaces its lyrics`() = runTest {
        val ports = FakePorts(tracks = { listOf(track(confidence = EditableLyricMatchConfidence.MEDIUM), track("七里香", EditableLyricMatchConfidence.LOW)) })
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1)), SongCompletionOptions())
        advanceUntilIdle()

        ports.gate = CompletableDeferred()
        coordinator.chooseTrack(coordinator.item(1).key, 1)
        runCurrent()
        assertTrue(coordinator.item(1).refreshing)
        assertNull("the lyrics of the other song are gone", coordinator.item(1).newLyrics)
        assertEquals(setOf(NAMES, COVER), coordinator.item(1).selected)

        // 等歌词时改过的勾选要保留
        coordinator.setSelected(coordinator.item(1).key, COVER, false)
        ports.gate!!.complete(Unit)
        advanceUntilIdle()
        val item = coordinator.item(1)
        assertFalse(item.refreshing)
        assertEquals("七里香", item.completion().title)
        assertEquals("[00:01.00]七里香", item.completion().lyrics?.text)
        assertEquals(setOf(NAMES, LYRICS), item.selected)
    }

    @Test
    fun `another song can be tried when the first one has nothing to offer`() = runTest {
        val ports = FakePorts(
            tracks = { listOf(track(), track("七里香")) },
            lyrics = { if (it.title == "七里香") listOf(lyrics("[00:01.00]七里香")) else emptyList() }
        )
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1)), SongCompletionOptions(parts = setOf(LYRICS)))
        advanceUntilIdle()
        assertEquals(SongCompletionPhase.NO_MATCH, coordinator.item(1).phase)
        assertTrue(coordinator.item(1).matches(SongCompletionFilter.ATTENTION))

        coordinator.chooseTrack(coordinator.item(1).key, 1)
        advanceUntilIdle()
        assertEquals(SongCompletionPhase.READY, coordinator.item(1).phase)
        assertEquals("[00:01.00]七里香", coordinator.item(1).completion().lyrics?.text)

        coordinator.chooseTrack(coordinator.item(1).key, 0)
        advanceUntilIdle()
        assertFalse(coordinator.item(1).hasSelection)
        assertTrue("the choice is still open", coordinator.item(1).reviewable)
    }

    @Test
    fun `stopping before anything ran does not leave the panel busy`() = runTest {
        val ports = FakePorts()
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1)), SongCompletionOptions())
        coordinator.cancel()
        advanceUntilIdle()
        assertEquals(SongCompletionStage.REVIEW, coordinator.session.value?.stage)

        coordinator.dismiss()
        coordinator.start(listOf(video(1)), SongCompletionOptions())
        advanceUntilIdle()
        coordinator.save()
        coordinator.cancel()
        advanceUntilIdle()
        assertEquals(SongCompletionStage.FINISHED, coordinator.session.value?.stage)
        assertTrue(ports.written.isEmpty())
    }

    @Test
    fun `stopping keeps what was found and later results are dropped`() = runTest {
        val ports = FakePorts(tracks = { query -> if (query.title.endsWith("1")) listOf(track()) else throw IOException("offline") })
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1), video(2)), SongCompletionOptions())
        advanceUntilIdle()
        assertEquals(SongCompletionPhase.READY, coordinator.item(1).phase)
        assertEquals(SongCompletionPhase.NO_MATCH, coordinator.item(2).phase)

        coordinator.dismiss()
        assertNull(coordinator.session.value)
        ports.gate = CompletableDeferred()
        coordinator.start(listOf(video(1)), SongCompletionOptions())
        runCurrent()
        assertFalse("one batch at a time", coordinator.start(listOf(video(2)), SongCompletionOptions()))
        coordinator.cancel()
        advanceUntilIdle()
        val session = coordinator.session.value!!
        assertTrue(session.cancelled)
        assertEquals(SongCompletionStage.REVIEW, session.stage)
        assertEquals(SongCompletionPhase.QUEUED, session.items.single().phase)
    }

    @Test
    fun `failed songs can be tried again without repeating the others`() = runTest {
        val ports = FakePorts().apply { failing += 2L }
        val coordinator = coordinator(ports)
        coordinator.start(listOf(video(1), video(2)), SongCompletionOptions())
        advanceUntilIdle()
        coordinator.save()
        advanceUntilIdle()
        assertEquals(1 to 1, ports.finished)

        ports.failing.clear()
        assertTrue(coordinator.retryFailed())
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L), ports.written.map { it.first })
        assertEquals(0, coordinator.session.value?.failedCount)
    }

    @Test
    fun `songs are saved in batches and one bad song does not take the others with it`() = runTest {
        val ports = FakePorts().apply { breaking += 2L }
        val coordinator = coordinator(ports)
        coordinator.start((1L..SongCompletionCoordinator.SAVE_BATCH + 2L).map { video(it) }, SongCompletionOptions())
        advanceUntilIdle()
        coordinator.save()
        advanceUntilIdle()

        assertEquals("the bad batch is tried one by one", listOf(25) + List(25) { 1 } + 2, ports.batches)
        assertEquals(SongCompletionPhase.FAILED, coordinator.item(2).phase)
        assertEquals(26 to 1, ports.finished)
    }

    @Test
    fun `stopping while saving finishes the songs in hand`() = runTest {
        val ports = FakePorts()
        val coordinator = coordinator(ports)
        coordinator.start((1L..SongCompletionCoordinator.SAVE_BATCH + 1L).map { video(it) }, SongCompletionOptions())
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>().also { ports.gate = it }
        coordinator.save()
        runCurrent()
        coordinator.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals((1L..SongCompletionCoordinator.SAVE_BATCH).toList(), ports.written.map { it.first })
        assertEquals(SongCompletionStage.FINISHED, coordinator.session.value?.stage)
        assertTrue(coordinator.session.value!!.cancelled)
    }

    @Test
    fun `selection can be changed for one part, one song or all songs`() = runTest {
        val coordinator = coordinator(FakePorts())
        coordinator.start(listOf(video(1), video(2)), SongCompletionOptions())
        advanceUntilIdle()
        val key = coordinator.item(1).key

        coordinator.setSelected(key, NAMES, false)
        assertEquals(setOf(COVER, LYRICS), coordinator.item(1).selected)
        assertNull(coordinator.item(1).completion().title)
        coordinator.setSelected(key, false)
        assertEquals(1, coordinator.session.value?.selectedCount)
        coordinator.setAllSelected(true)
        assertEquals(2, coordinator.session.value?.selectedCount)
        coordinator.setAllSelected(false)
        assertFalse(coordinator.save())
    }

    private fun TestScope.coordinator(ports: SongCompletionPorts) = SongCompletionCoordinator(ports, this)

    private fun SongCompletionCoordinator.item(id: Long): SongCompletionItem = session.value!!.items.single { it.song.id == id }
}
