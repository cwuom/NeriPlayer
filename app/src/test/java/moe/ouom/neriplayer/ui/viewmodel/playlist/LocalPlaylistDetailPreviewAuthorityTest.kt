package moe.ouom.neriplayer.ui.viewmodel.playlist

import android.app.Application
import androidx.lifecycle.viewModelScope
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class LocalPlaylistDetailPreviewAuthorityTest {
    @Test
    fun `late legacy preview cannot replace an authoritative resolved missing playlist`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = mock(LocalPlaylistRepository::class.java)
        val preview = CompletableDeferred<LocalPlaylist?>()
        val previewStarted = CompletableDeferred<Unit>()
        `when`(repository.playlists).thenReturn(MutableStateFlow(emptyList()))
        `when`(repository.initializationReadyFlow).thenReturn(MutableStateFlow(false))
        `when`(repository.awaitInitialized()).thenReturn(true)
        doAnswer { call ->
            previewStarted.complete(Unit)
            // suspend 方法的 JVM 最后一个参数就是其返回值的 continuation
            @Suppress("UNCHECKED_CAST")
            val continuation = call.rawArguments.last() as Continuation<LocalPlaylist?>
            val action: suspend () -> LocalPlaylist? = { preview.await() }
            action.startCoroutineUninterceptedOrReturn(continuation)
        }.`when`(repository).readFastPlaylist(2)
        var model: LocalPlaylistDetailViewModel? = null
        try {
            val viewModel = LocalPlaylistDetailViewModel(mock(Application::class.java)) { repository }
            model = viewModel
            viewModel.start(2)
            testScheduler.runCurrent()

            assertTrue(previewStarted.isCompleted)
            assertTrue(viewModel.uiState.value.isResolved)
            assertNull(viewModel.uiState.value.playlist)
            preview.complete(LocalPlaylist(id = 2, name = "stale preview"))
            testScheduler.runCurrent()

            assertTrue(viewModel.uiState.value.isResolved)
            assertEquals(2L, viewModel.uiState.value.requestedPlaylistId)
            assertNull(viewModel.uiState.value.playlist)
        } finally {
            model?.viewModelScope?.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `opening a playlist that is already loaded does not read it from the database again`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = mock(LocalPlaylistRepository::class.java)
        val loaded = LocalPlaylist(id = 2, name = "loaded")
        `when`(repository.playlists).thenReturn(MutableStateFlow(listOf(loaded)))
        `when`(repository.initializationReadyFlow).thenReturn(MutableStateFlow(true))
        `when`(repository.awaitInitialized()).thenReturn(true)
        val viewModel = LocalPlaylistDetailViewModel(mock(Application::class.java)) { repository }
        try {
            viewModel.start(2)
            testScheduler.runCurrent()

            assertEquals(loaded, viewModel.uiState.value.playlist)
            assertTrue(viewModel.uiState.value.isResolved)
            verify(repository, never()).readFastPlaylist(2)
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
