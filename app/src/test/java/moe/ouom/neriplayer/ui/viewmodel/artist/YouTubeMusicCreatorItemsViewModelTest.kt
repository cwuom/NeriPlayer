package moe.ouom.neriplayer.ui.viewmodel.artist

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorBrowseEndpoint
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemType
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemsPage
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSection
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.invocation.InvocationOnMock
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class YouTubeMusicCreatorItemsViewModelTest {
    private val viewModels = mutableListOf<YouTubeMusicCreatorItemsViewModel>()
    private val endpoint = YouTubeMusicCreatorBrowseEndpoint("UC_a", "songs")
    private val section = YouTubeMusicCreatorSection(
        title = "Songs",
        items = listOf(song(1)),
        moreEndpoint = endpoint
    )

    @After
    fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    @Test
    fun `repeated load more taps before dispatch request only one page`() = runTest {
        val (viewModel, client) = fixture()
        `when`(client.getCreatorItemsContinuation("next"))
            .thenReturn(page(2).copy(continuation = null))

        viewModel.loadMore()
        viewModel.loadMore()
        advanceUntilIdle()

        verify(client, times(1)).getCreatorItemsContinuation("next")
        assertEquals(listOf(song(1), song(2)), viewModel.uiState.value.items)
        assertFalse(viewModel.uiState.value.loadingMore)
    }

    @Test
    fun `cancelled queue cleanup after same section refresh keeps the new queue loading`() = runTest {
        val (viewModel, client) = fixture()
        val queues = mutableListOf<Continuation<YouTubeMusicCreatorItemsPage>>()
        doAnswer { it.capturePage(queues) }.`when`(client).getCreatorItems(endpoint, section.title)
        viewModel.playSong(song(1))
        runCurrent()
        doReturn(page(1)).`when`(client).getCreatorItems(endpoint, section.title)
        viewModel.start(section, forceRefresh = true)
        advanceUntilIdle()
        doAnswer { it.capturePage(queues) }.`when`(client).getCreatorItems(endpoint, section.title)
        viewModel.playSong(song(1))
        runCurrent()

        queues.first().resume(page(2).copy(continuation = null))
        runCurrent()

        try {
            assertTrue(viewModel.uiState.value.playbackQueueLoading)
            assertNull(viewModel.uiState.value.playbackQueueError)
        } finally {
            viewModel.viewModelScope.cancel()
            queues.last().resume(page(3).copy(continuation = null))
            advanceUntilIdle()
        }
    }

    @Test
    fun `refresh completion preserves a queue started from retained items`() = runTest {
        val (viewModel, client) = fixture()
        val pages = mutableListOf<Continuation<YouTubeMusicCreatorItemsPage>>()
        doAnswer { it.capturePage(pages) }.`when`(client).getCreatorItems(endpoint, section.title)
        viewModel.start(section, forceRefresh = true)
        runCurrent()
        viewModel.playSong(song(1))
        runCurrent()
        assertTrue(viewModel.uiState.value.playbackQueueLoading)

        pages.first().resume(page(1))
        runCurrent()

        try {
            assertFalse(viewModel.uiState.value.loading)
            assertTrue(viewModel.uiState.value.playbackQueueLoading)
        } finally {
            viewModel.viewModelScope.cancel()
            pages.last().resume(page(2).copy(continuation = null))
            advanceUntilIdle()
        }
    }

    @Test
    fun `old page after refresh cannot change the new continuation or loading flag`() = runTest {
        val (viewModel, client) = fixture()
        val pages = mutableListOf<Continuation<YouTubeMusicCreatorItemsPage>>()
        doAnswer { it.capturePage(pages) }.`when`(client).getCreatorItemsContinuation("next")
        viewModel.loadMore()
        runCurrent()
        viewModel.start(section, forceRefresh = true)
        advanceUntilIdle()
        viewModel.loadMore()
        runCurrent()

        pages.first().resume(page(9).copy(continuation = "obsolete"))
        runCurrent()

        try {
            assertEquals(listOf(song(1)), viewModel.uiState.value.items)
            assertEquals("next", viewModel.uiState.value.continuation)
            assertTrue(viewModel.uiState.value.loadingMore)
        } finally {
            pages.last().resume(page(2).copy(continuation = null))
            advanceUntilIdle()
        }
        assertEquals(listOf(song(1), song(2)), viewModel.uiState.value.items)
        assertFalse(viewModel.uiState.value.loadingMore)
    }

    @Test
    fun `catalog change rejects an old playback queue before the screen restarts`() = runTest {
        YouTubeContentSettings.initialize(ApplicationProvider.getApplicationContext())
        val original = YouTubeContentSettings.preferences.value
        val (viewModel, client) = fixture()
        val pages = mutableListOf<Continuation<YouTubeMusicCreatorItemsPage>>()
        doAnswer { it.capturePage(pages) }.`when`(client).getCreatorItems(endpoint, section.title)
        val emitted = mutableListOf<YouTubeMusicCreatorPlaybackQueue>()
        backgroundScope.launch { viewModel.playbackRequests.collect { emitted += it } }
        viewModel.playSong(song(1))
        runCurrent()
        try {
            YouTubeContentSettings.publish(original.copy(hideExplicit = !original.hideExplicit))
            pages.single().resume(page(2).copy(continuation = null))
            runCurrent()

            assertTrue("the previous catalog must not emit a playback request", emitted.isEmpty())
        } finally {
            YouTubeContentSettings.publish(original)
        }
    }

    private suspend fun TestScope.fixture(): Pair<YouTubeMusicCreatorItemsViewModel, YouTubeMusicClient> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val client = mock(YouTubeMusicClient::class.java)
        `when`(client.getCreatorItems(endpoint, section.title)).thenReturn(page(1))
        val viewModel = YouTubeMusicCreatorItemsViewModel(mock(Application::class.java), client, dispatcher)
            .also(viewModels::add)
        viewModel.start(section)
        advanceUntilIdle()
        return viewModel to client
    }

    private fun page(index: Int) = YouTubeMusicCreatorItemsPage(
        title = section.title,
        items = listOf(song(index)),
        continuation = "next"
    )

    private fun InvocationOnMock.capturePage(pages: MutableList<Continuation<YouTubeMusicCreatorItemsPage>>): Any {
        // mockito removes the suspend continuation from its regular argument list
        @Suppress("UNCHECKED_CAST")
        val continuation = rawArguments.last() as Continuation<YouTubeMusicCreatorItemsPage>
        pages += continuation
        return COROUTINE_SUSPENDED
    }

    private fun song(index: Int) = YouTubeMusicCreatorItem(
        type = YouTubeMusicCreatorItemType.Song,
        title = "Song $index",
        subtitle = "Artist",
        coverUrl = "",
        videoId = "video-$index"
    )
}
