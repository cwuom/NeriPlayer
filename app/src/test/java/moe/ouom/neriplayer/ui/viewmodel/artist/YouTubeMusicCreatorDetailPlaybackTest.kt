package moe.ouom.neriplayer.ui.viewmodel.artist

import android.app.Application
import moe.ouom.neriplayer.ui.i18n.UiText
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorBrowseEndpoint
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorDetail
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorHeader
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItem
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemType
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorItemsPage
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSection
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeMusicCreatorDetailPlaybackTest {

    private val application: Application = mock(Application::class.java) { invocation ->
        if (invocation.method.name == "getString") invocation.arguments.joinToString("|") else null
    }
    private val viewModels = mutableListOf<YouTubeMusicCreatorDetailViewModel>()

    @Test
    fun `playing a section song loads the remaining pages and emits the queue`() = runViewModelTest {
        val viewModel = loadedViewModel()
        val requestedTitles = mutableListOf<String>()
        viewModel.fetchCreatorItems = { _, title ->
            requestedTitles += title
            YouTubeMusicCreatorItemsPage(title = title, items = listOf(song(2)), continuation = "next")
        }
        viewModel.fetchCreatorItemsContinuation = {
            YouTubeMusicCreatorItemsPage(title = "Songs", items = listOf(song(3)))
        }
        val section = YouTubeMusicCreatorSection(
            title = "Songs",
            items = listOf(song(1)),
            moreEndpoint = YouTubeMusicCreatorBrowseEndpoint("UC_a", "songs")
        )
        val queue = async { viewModel.playbackRequests.first() }
        runCurrent()

        viewModel.playSectionSong(section, song(2))

        val emitted = queue.await()
        assertEquals(listOf("Song 1", "Song 2", "Song 3"), emitted.songs.map { it.name })
        assertEquals(1, emitted.startIndex)
        assertEquals(listOf("Songs"), requestedTitles)
        runCurrent()
        assertNull(viewModel.uiState.value.playbackQueueLoadingSectionKey)
    }

    @Test
    fun `a section without playable songs reports a section error`() = runViewModelTest {
        val viewModel = loadedViewModel()
        val section = YouTubeMusicCreatorSection(title = "Albums", items = listOf(song(1).copy(videoId = "")))

        viewModel.playSectionSong(section, section.items.first())

        val state = viewModel.uiState.first { it.playbackQueueError != null }
        assertEquals(youtubeMusicCreatorSectionKey(section), state.playbackQueueErrorSectionKey)
        assertEquals(
            UiText.Resource(
                CoreCommonR.string.youtube_creator_items_load_failed,
                listOf("Albums", UiText.Literal("No playable YouTube Music items"))
            ),
            state.playbackQueueError
        )
        assertNull(state.playbackQueueLoadingSectionKey)
    }

    @Test
    fun `a slow section load shows loading and ignores taps until the queue arrives`() = runViewModelTest {
        val viewModel = loadedViewModel()
        val gate = CompletableDeferred<Unit>()
        val requestedTitles = mutableListOf<String>()
        viewModel.fetchCreatorItems = { _, title ->
            requestedTitles += title
            gate.await()
            YouTubeMusicCreatorItemsPage(title = title, items = listOf(song(2)))
        }
        val section = YouTubeMusicCreatorSection(
            title = "Songs",
            items = listOf(song(1)),
            moreEndpoint = YouTubeMusicCreatorBrowseEndpoint("UC_a", "songs")
        )
        val otherSection = section.copy(title = "Singles")

        viewModel.playSectionSong(section, song(1))
        runCurrent()
        assertEquals(youtubeMusicCreatorSectionKey(section), viewModel.uiState.value.playbackQueueLoadingSectionKey)

        viewModel.playSectionSong(otherSection, song(1))
        val queue = async { viewModel.playbackRequests.first() }
        runCurrent()
        gate.complete(Unit)

        assertEquals(listOf("Song 1", "Song 2"), queue.await().songs.map { it.name })
        assertEquals(listOf("Songs"), requestedTitles)
        runCurrent()
        assertNull(viewModel.uiState.value.playbackQueueLoadingSectionKey)
    }

    @Test
    fun `cancelled queue cleanup after refresh keeps the newer queue loading`() = runViewModelTest {
        val viewModel = loadedViewModel()
        val oldStarted = CompletableDeferred<Unit>()
        val newStarted = CompletableDeferred<Unit>()
        val oldGate = CompletableDeferred<Unit>()
        val newGate = CompletableDeferred<Unit>()
        val section = YouTubeMusicCreatorSection(
            title = "Songs",
            items = listOf(song(1)),
            moreEndpoint = YouTubeMusicCreatorBrowseEndpoint("UC_a", "songs")
        )
        viewModel.fetchCreatorItems = { _, title ->
            if (title == "Songs") {
                oldStarted.complete(Unit)
                withContext(NonCancellable) { oldGate.await() }
            } else {
                newStarted.complete(Unit)
                newGate.await()
            }
            YouTubeMusicCreatorItemsPage(title = title, items = listOf(song(2)))
        }
        try {
            viewModel.playSectionSong(section, song(1))
            oldStarted.await()
            runCurrent()
            val oldQueue = viewModel.viewModelScope.coroutineContext[Job]!!.children.single { it.isActive }

            viewModel.start(creator("UC_a"), forceRefresh = true)
            viewModel.uiState.first { !it.loading }
            val newSection = section.copy(title = "Singles")
            viewModel.playSectionSong(newSection, song(1))
            newStarted.await()
            oldGate.complete(Unit)
            oldQueue.join()
            runCurrent()

            assertEquals(
                youtubeMusicCreatorSectionKey(newSection),
                viewModel.uiState.value.playbackQueueLoadingSectionKey
            )
            assertNull(viewModel.uiState.value.playbackQueueError)
        } finally {
            oldGate.complete(Unit)
            newGate.complete(Unit)
        }
    }

    @Test
    fun `detail refresh completion preserves a queue started from the retained detail`() = runViewModelTest {
        val refreshGate = CompletableDeferred<Unit>()
        var loads = 0
        val viewModel = YouTubeMusicCreatorDetailViewModel(application) { creator ->
            if (++loads > 1) refreshGate.await()
            detail(creator)
        }.also(viewModels::add)
        viewModel.start(creator("UC_a"))
        viewModel.uiState.first { !it.loading }
        val queueStarted = CompletableDeferred<Unit>()
        val queueGate = CompletableDeferred<Unit>()
        viewModel.fetchCreatorItems = { _, title ->
            queueStarted.complete(Unit)
            queueGate.await()
            YouTubeMusicCreatorItemsPage(title = title, items = listOf(song(2)))
        }
        val section = YouTubeMusicCreatorSection(
            title = "Songs",
            items = listOf(song(1)),
            moreEndpoint = YouTubeMusicCreatorBrowseEndpoint("UC_a", "songs")
        )
        try {
            viewModel.start(creator("UC_a"), forceRefresh = true)
            viewModel.playSectionSong(section, song(1))
            queueStarted.await()
            refreshGate.complete(Unit)
            viewModel.uiState.first { !it.loading }

            assertEquals(
                youtubeMusicCreatorSectionKey(section),
                viewModel.uiState.value.playbackQueueLoadingSectionKey
            )
        } finally {
            refreshGate.complete(Unit)
            queueGate.complete(Unit)
        }
    }

    @Test
    fun `test cleanup joins blocked queue IO before resetting Main`() {
        val queueStarted = CompletableDeferred<Unit>()
        val cleanupStarted = CompletableDeferred<Unit>()
        val releaseCleanup = CompletableDeferred<Unit>()
        val cleanupFinished = CompletableDeferred<Unit>()
        var owner: Job? = null
        var scheduler: TestCoroutineScheduler? = null
        try {
            runViewModelTest {
                scheduler = testScheduler
                val viewModel = loadedViewModel()
                owner = viewModel.viewModelScope.coroutineContext[Job]
                viewModel.fetchCreatorItems = { _, _ ->
                    queueStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cleanupStarted.complete(Unit)
                            releaseCleanup.await()
                            cleanupFinished.complete(Unit)
                        }
                    }
                }
                backgroundScope.launch {
                    cleanupStarted.await()
                    releaseCleanup.complete(Unit)
                }
                val section = YouTubeMusicCreatorSection(
                    title = "Songs",
                    items = listOf(song(1)),
                    moreEndpoint = YouTubeMusicCreatorBrowseEndpoint("UC_a", "songs")
                )
                viewModel.playSectionSong(section, song(1))
                queueStarted.await()
            }

            assertTrue("queue IO cleanup must finish before the test scope returns", cleanupFinished.isCompleted)
            assertTrue("the owned ViewModel job must be joined", owner?.isCompleted == true)
        } finally {
            val pendingOwner = owner?.takeUnless { it.isCompleted }
            if (pendingOwner == null) {
                releaseCleanup.complete(Unit)
            } else {
                val dispatcher = StandardTestDispatcher(checkNotNull(scheduler))
                Dispatchers.setMain(dispatcher)
                try {
                    releaseCleanup.complete(Unit)
                    runTest(dispatcher) { pendingOwner.cancelAndJoin() }
                } finally {
                    Dispatchers.resetMain()
                }
            }
        }
    }

    private fun runViewModelTest(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            try {
                val jobs = viewModels.map { checkNotNull(it.viewModelScope.coroutineContext[Job]) }
                jobs.forEach { it.cancel() }
                withContext(NonCancellable) { jobs.joinAll() }
            } finally {
                Dispatchers.resetMain()
            }
        }
    }

    private suspend fun loadedViewModel(): YouTubeMusicCreatorDetailViewModel {
        val viewModel = YouTubeMusicCreatorDetailViewModel(application) { creator -> detail(creator) }
            .also(viewModels::add)
        viewModel.start(creator("UC_a"))
        viewModel.uiState.first { !it.loading }
        return viewModel
    }

    private fun song(index: Int) = YouTubeMusicCreatorItem(
        type = YouTubeMusicCreatorItemType.Song,
        title = "Song $index",
        subtitle = "Artist",
        coverUrl = "",
        videoId = "video-$index"
    )

    private fun creator(browseId: String) = YouTubeMusicCreatorSummary(
        browseId = browseId,
        title = "Creator $browseId",
        subtitle = "",
        coverUrl = ""
    )

    private fun detail(creator: YouTubeMusicCreatorSummary) = YouTubeMusicCreatorDetail(
        header = YouTubeMusicCreatorHeader(
            browseId = creator.browseId,
            title = creator.title,
            subtitle = creator.subtitle,
            coverUrl = creator.coverUrl
        ),
        sections = emptyList()
    )
}
