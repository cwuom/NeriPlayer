package moe.ouom.neriplayer.ui.viewmodel.artist

import android.app.Application
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderContent
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderContentKind
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderContentPage
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderProfile
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderVideo
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderVideoPage
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class BiliUploaderDetailViewModelPagingTest {
    private val viewModels = mutableListOf<BiliUploaderDetailViewModel>()

    @After
    fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    @Test
    fun `old video page cannot enter another uploader or clear its loading state`() = runTest {
        val (viewModel, client) = fixture()
        viewModel.start(summary(1))
        advanceUntilIdle()
        lateinit var oldPage: Continuation<UploaderVideoPage>
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val response = invocation.rawArguments.last() as Continuation<UploaderVideoPage>
            oldPage = response
            COROUTINE_SUSPENDED
        }.`when`(client).getUploaderVideos(1, 2)
        viewModel.loadMoreVideos()
        runCurrent()

        viewModel.start(summary(2))
        advanceUntilIdle()
        lateinit var newPage: Continuation<UploaderVideoPage>
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val response = invocation.rawArguments.last() as Continuation<UploaderVideoPage>
            newPage = response
            COROUTINE_SUSPENDED
        }.`when`(client).getUploaderVideos(2, 2)
        viewModel.loadMoreVideos()
        runCurrent()
        oldPage.resume(videoPage(1, 2))
        runCurrent()

        assertEquals(listOf("BV2-1"), viewModel.uiState.value.videos.map { it.bvid })
        assertTrue(viewModel.uiState.value.videosLoadingMore)
        newPage.resume(videoPage(2, 2))
        advanceUntilIdle()
        assertEquals(listOf("BV2-1", "BV2-2"), viewModel.uiState.value.videos.map { it.bvid })
        assertFalse(viewModel.uiState.value.videosLoadingMore)
    }

    @Test
    fun `old content failure after refresh cannot clear a newer request`() = runTest {
        val (viewModel, client) = fixture()
        viewModel.start(summary(1))
        advanceUntilIdle()
        val pages = mutableListOf<Continuation<UploaderContentPage>>()
        doAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val response = invocation.rawArguments.last() as Continuation<UploaderContentPage>
            pages += response
            COROUTINE_SUSPENDED
        }.`when`(client).getUploaderContents(1, 2)
        viewModel.loadMoreContents()
        runCurrent()
        viewModel.start(summary(1), forceRefresh = true)
        advanceUntilIdle()
        viewModel.loadMoreContents()
        runCurrent()

        pages[0].resumeWith(Result.failure(IOException("Old request failed")))
        runCurrent()
        assertTrue(viewModel.uiState.value.contentsLoadingMore)
        assertNull(viewModel.uiState.value.error)
        pages[1].resume(contentPage(1, 2))
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L), viewModel.uiState.value.collections.map { it.id })
        assertFalse(viewModel.uiState.value.contentsLoadingMore)
    }

    @Test
    fun `a retried page takes the failure away`() = runTest {
        val (viewModel, client) = fixture()
        viewModel.start(summary(1))
        advanceUntilIdle()
        var broken = true
        doAnswer { if (broken) throw IOException("offline") else videoPage(1, 2) }.`when`(client).getUploaderVideos(1, 2)
        doAnswer { if (broken) throw IOException("offline") else contentPage(1, 2) }.`when`(client).getUploaderContents(1, 2)
        viewModel.loadMoreVideos()
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.videosHasMore)

        broken = false
        viewModel.loadMoreVideos()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.error)
        assertEquals(listOf("BV1-1", "BV1-2"), viewModel.uiState.value.videos.map { it.bvid })

        broken = true
        viewModel.loadMoreContents()
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.error)
        broken = false
        viewModel.loadMoreContents()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.error)
        assertEquals(listOf(1L, 2L), viewModel.uiState.value.collections.map { it.id })
    }

    @Test
    fun `repeated video taps before dispatch request only one next page`() = runTest {
        val (viewModel, client) = fixture()
        viewModel.start(summary(1))
        advanceUntilIdle()

        viewModel.loadMoreVideos()
        viewModel.loadMoreVideos()
        advanceUntilIdle()

        verify(client, times(1)).getUploaderVideos(1, 2)
        assertEquals(listOf("BV1-1", "BV1-2"), viewModel.uiState.value.videos.map { it.bvid })
    }

    @Test
    fun `repeated content taps before dispatch request only one next page`() = runTest {
        val (viewModel, client) = fixture()
        viewModel.start(summary(1))
        advanceUntilIdle()

        viewModel.loadMoreContents()
        viewModel.loadMoreContents()
        advanceUntilIdle()

        verify(client, times(1)).getUploaderContents(1, 2)
        assertEquals(listOf(1L, 2L), viewModel.uiState.value.collections.map { it.id })
    }

    private suspend fun TestScope.fixture(): Pair<BiliUploaderDetailViewModel, BiliClient> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val client = mock(BiliClient::class.java)
        `when`(client.getUploaderProfile(anyLong())).thenAnswer { invocation ->
            val mid = invocation.getArgument<Long>(0)
            UploaderProfile(mid, "Uploader $mid", "", "", "")
        }
        `when`(client.getUploaderVideos(anyLong(), anyInt(), anyInt(), anyString())).thenAnswer { invocation ->
            videoPage(invocation.getArgument(0), invocation.getArgument(1))
        }
        `when`(client.getUploaderContents(anyLong(), anyInt(), anyInt())).thenAnswer { invocation ->
            contentPage(invocation.getArgument(0), invocation.getArgument(1))
        }
        val viewModel = BiliUploaderDetailViewModel(mock(Application::class.java), client, dispatcher)
        viewModels += viewModel
        return viewModel to client
    }

    private fun summary(mid: Long) = BiliUploaderSummary(mid, "Uploader $mid", "")

    private fun videoPage(mid: Long, page: Int) = UploaderVideoPage(
        page, 30, 2, listOf(UploaderVideo(page.toLong(), "BV$mid-$page", "Video $page", "", 1,
            mid, "Uploader $mid", null, null)), hasMore = page == 1
    )

    private fun contentPage(mid: Long, page: Int) = UploaderContentPage(
        page, 20, listOf(UploaderContent(page.toLong(), mid, UploaderContentKind.COLLECTION,
            "Collection $page", "", "", 1)), emptyList(), hasMore = page == 1
    )
}
