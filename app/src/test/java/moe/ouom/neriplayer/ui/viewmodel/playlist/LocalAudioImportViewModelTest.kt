package moe.ouom.neriplayer.ui.viewmodel.playlist

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.local.LocalAudioScanProgress
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LocalAudioImportViewModelTest {
    private val repository = mock(LocalPlaylistRepository::class.java)
    private val scanner = FakeScanner()
    private val results = mutableListOf<LocalAudioImportResult>()
    private lateinit var viewModel: LocalAudioImportViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        `when`(repository.playlists).thenReturn(MutableStateFlow(emptyList()))
        viewModel = LocalAudioImportViewModel(
            ApplicationProvider.getApplicationContext(), { null }, scanner
        ) { repository }
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun finishScan(songs: List<SongItem>, completed: Boolean = true) {
        scanner.pending.last().complete(LocalAudioImportResult(songs, failedCount = 0, completed = completed))
    }

    @Test
    fun `a folder scan ends in a preview with the found songs`() = runTest {
        val folder = Uri.parse("content://tree/music")
        viewModel.scan(folder) { results += it }
        assertTrue(viewModel.previewState.value.run { visible && isScanning })
        assertEquals(listOf<Uri?>(folder), scanner.scanned)

        finishScan(listOf(song(1), song(2)))

        val preview = viewModel.previewState.first { !it.isScanning && it.songs.isNotEmpty() }
        assertTrue(preview.visible)
        assertEquals(listOf("song 1", "song 2"), preview.songs.map { it.name })
        assertEquals(1, results.size)
    }

    @Test
    fun `an unfinished scan closes the preview and reports why`() = runTest {
        viewModel.scan(folderUri = null) { results += it }
        finishScan(listOf(song(1)), completed = false)

        assertFalse(viewModel.previewState.value.visible)
        assertFalse(results.single().completed)
    }

    @Test
    fun `a newer scan replaces one that is still running`() = runTest {
        viewModel.scan(folderUri = null) { results += it }
        viewModel.scan(Uri.parse("content://tree/new")) { results += it }
        scanner.pending.first().complete(LocalAudioImportResult(listOf(song(1)), failedCount = 0))
        assertTrue(viewModel.previewState.value.isScanning)

        finishScan(listOf(song(2)))

        val preview = viewModel.previewState.first { !it.isScanning && it.songs.isNotEmpty() }
        assertEquals(listOf("song 2"), preview.songs.map { it.name })
        assertEquals(1, results.size)
    }

    @Test
    fun `leaving the preview stops the scan`() = runTest {
        viewModel.scan(folderUri = null) { results += it }

        viewModel.clearPreview()
        finishScan(listOf(song(1)))

        assertEquals(LocalScanPreviewState(), viewModel.previewState.value)
        assertTrue(results.isEmpty())
    }

    @Test
    fun `hiding a song also takes it out of the selection`() = runTest {
        viewModel.scan(folderUri = null) {}
        val first = song(1).copy(name = "Same", artist = "Artist")
        val copy = song(2).copy(name = "Same", artist = "Artist")
        finishScan(listOf(first, copy))
        viewModel.previewState.first { !it.isScanning && it.songs.isNotEmpty() }

        viewModel.updateSelection(setOf(first.stableKey(), copy.stableKey()))
        viewModel.updateHideDuplicateSongs(true)

        assertEquals(setOf(first.stableKey()), viewModel.previewState.value.selectedKeys)
    }

    @Test
    fun `imports report what was added and failures keep the count`() = runTest {
        val songs = listOf(song(1), song(2))
        `when`(repository.addScannedSongsToLocalFilesPlaylistWithResult(songs))
            .thenReturn(LocalPlaylistSongAddResult(listOf(songs[0])))
        val playlist = LocalPlaylist(id = 8L, name = "Mix", songs = songs.toMutableList())
        `when`(repository.createPlaylistWithScannedSongs("Mix", songs)).thenReturn(playlist)
        `when`(repository.addScannedSongsToPlaylistWithResult(8L, songs)).thenThrow(IllegalStateException("gone"))
        val imports = mutableListOf<LocalAudioImportUiResult>()

        viewModel.importSongs(songs) { imports += it }
        viewModel.createPlaylist("Mix", songs) { imports += it }
        viewModel.addToPlaylist(8L, songs) { imports += it }

        assertEquals(listOf(songs[0]), imports[0].addedSongs)
        assertEquals(playlist, imports[1].createdPlaylist)
        assertEquals(LocalAudioImportUiResult(importedCount = 0, failedCount = 2), imports[2])
    }

    @Test
    fun `importing the whole device finishes without the page that started it`() = runTest {
        val songs = listOf(song(1), song(2))
        `when`(repository.addScannedSongsToLocalFilesPlaylistWithResult(songs)).thenReturn(LocalPlaylistSongAddResult(songs))
        val imports = mutableListOf<LocalAudioImportUiResult>()

        viewModel.importDevice({ results += it }) { imports += it }
        viewModel.importDevice({ results += it }) { imports += it }
        assertTrue(viewModel.importingDevice.value)
        assertEquals(1, scanner.scanned.size)

        finishScan(songs)
        viewModel.importingDevice.first { !it }

        assertEquals(1, results.size)
        assertEquals(2, imports.single().importedCount)
        assertEquals(LocalScanPreviewState(), viewModel.previewState.value)
    }

    @Test
    fun `the device can be scanned again after nothing was found or the scan was stopped`() = runTest {
        viewModel.importDevice({ results += it }) {}
        finishScan(emptyList())
        viewModel.importingDevice.first { !it }

        viewModel.importDevice({ results += it }) {}
        viewModel.clearPreview()
        viewModel.importingDevice.first { !it }

        viewModel.importDevice({ results += it }) {}
        assertTrue(viewModel.importingDevice.value)
        assertEquals(3, scanner.scanned.size)
    }

    private class FakeScanner : LocalAudioScanner {
        val scanned = mutableListOf<Uri?>()
        val pending = mutableListOf<CompletableDeferred<LocalAudioImportResult>>()

        override suspend fun scan(folderUri: Uri?, onProgress: (LocalAudioScanProgress) -> Unit): LocalAudioImportResult {
            scanned += folderUri
            return CompletableDeferred<LocalAudioImportResult>().also { pending += it }.await()
        }

        override suspend fun hydrate(song: SongItem): SongItem = song
    }

    private fun song(id: Long) = SongItem(
        id = id, name = "song $id", artist = "artist $id", album = "album", albumId = 0L, durationMs = 1_000L,
        coverUrl = null, mediaUri = "/music/$id.mp3", localFilePath = "/music/$id.mp3", channelId = "local", audioId = "$id"
    )
}
