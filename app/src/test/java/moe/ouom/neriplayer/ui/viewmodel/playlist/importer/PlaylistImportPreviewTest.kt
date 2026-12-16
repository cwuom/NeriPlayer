package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistImportPreviewTest {
    private var previewScope: CoroutineScope? = null

    @After
    fun tearDown() {
        previewScope?.cancel()
    }

    @Test
    fun `music that was playing is paused and resumed around a preview`() = runTest {
        val engine = FakeEngine(playing = true)
        val preview = preview(engine)

        preview.toggle(candidate(1))
        advanceUntilIdle()
        assertFalse(engine.mainPlaying.value)
        assertEquals(ImportPreviewState("BILIBILI:1", playing = true, fraction = 0.5f), preview.state.value)

        engine.ending.complete(true)
        advanceUntilIdle()
        assertNull(preview.state.value)
        assertTrue(engine.mainPlaying.value)
    }

    @Test
    fun `music stays paused when the system interrupts a preview`() = runTest {
        val engine = FakeEngine(playing = true)
        val preview = preview(engine)
        preview.toggle(candidate(1))
        advanceUntilIdle()

        engine.ending.complete(false)
        advanceUntilIdle()

        assertNull(preview.state.value)
        assertFalse(engine.mainPlaying.value)
        assertEquals(0, engine.resumeCalls)
    }

    @Test
    fun `parts of one video are previewed separately`() = runTest {
        val engine = FakeEngine(playing = false)
        val preview = preview(engine)
        val first = candidate(1).let { it.copy(song = it.song.copy(subAudioId = "101")) }
        val second = candidate(1).let { it.copy(song = it.song.copy(subAudioId = "102")) }

        preview.toggle(first)
        advanceUntilIdle()
        preview.toggle(second)
        advanceUntilIdle()

        assertEquals(second.key, preview.state.value?.key)
        assertEquals(1, engine.active)
    }

    @Test
    fun `tapping the same song again stops it and leaves a paused player alone`() = runTest {
        val engine = FakeEngine(playing = false)
        val preview = preview(engine)

        preview.toggle(candidate(1))
        advanceUntilIdle()
        preview.toggle(candidate(1))
        advanceUntilIdle()

        assertNull(preview.state.value)
        assertEquals(0, engine.resumeCalls)
        assertEquals(0, engine.active)
    }

    @Test
    fun `switching songs keeps the music paused until the last preview ends`() = runTest {
        val engine = FakeEngine(playing = true)
        val preview = preview(engine)

        preview.toggle(candidate(1))
        advanceUntilIdle()
        preview.toggle(candidate(2))
        advanceUntilIdle()
        assertEquals("BILIBILI:2", preview.state.value?.key)
        assertEquals(1, engine.active)
        assertEquals(0, engine.resumeCalls)

        preview.stop()
        assertEquals(1, engine.resumeCalls)
    }

    @Test
    fun `starting the player yourself ends the preview`() = runTest {
        val engine = FakeEngine(playing = true)
        val preview = preview(engine)
        preview.toggle(candidate(1))
        advanceUntilIdle()

        engine.mainPlaying.value = true
        advanceUntilIdle()

        assertNull(preview.state.value)
        assertEquals(0, engine.resumeCalls)
        assertEquals(0, engine.active)
    }

    @Test
    fun `failures and listen together rooms are reported`() = runTest {
        val broken = FakeEngine(playing = true, failure = IOException("403"))
        val preview = preview(broken)
        val notices = mutableListOf<PlaylistImportNotice>()
        requireNotNull(previewScope).launch { preview.notices.collect { notices += it } }
        advanceUntilIdle()

        preview.toggle(candidate(1))
        advanceUntilIdle()
        assertNull(preview.state.value)
        assertTrue(broken.mainPlaying.value)

        broken.blocked = true
        preview.toggle(candidate(1))
        advanceUntilIdle()
        assertEquals(listOf(PlaylistImportNotice.PREVIEW_FAILED, PlaylistImportNotice.PREVIEW_BLOCKED), notices)
    }

    private fun TestScope.preview(engine: FakeEngine): PlaylistImportPreview {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        previewScope = scope
        return PlaylistImportPreview(scope, engine)
    }

    private fun candidate(id: Long) = ImportMatchCandidate(
        song = SongItem(
            id = id,
            name = "晴天",
            artist = "某个UP主",
            album = "",
            albumId = 0L,
            durationMs = 240_000L,
            coverUrl = null
        ),
        source = ImportMatchSource.BILIBILI,
        score = 90,
        reading = PlaylistImportReading("晴天", "周杰伦")
    )
}

private class FakeEngine(playing: Boolean, private val failure: Exception? = null) : ImportPreviewEngine {
    override var blocked = false
    override val mainPlaying = MutableStateFlow(playing)
    val ending = CompletableDeferred<Boolean>()
    var resumeCalls = 0
    var active = 0

    override fun pauseMain() {
        mainPlaying.value = false
    }

    override fun resumeMain() {
        resumeCalls++
        mainPlaying.value = true
    }

    override suspend fun resolveUrl(candidate: ImportMatchCandidate): String = "https://example.test/${candidate.key}"

    override suspend fun play(url: String, onProgress: (fraction: Float) -> Unit): Boolean {
        active++
        return try {
            onProgress(0.5f)
            failure?.let { throw it }
            ending.await()
        } finally {
            active--
        }
    }
}
