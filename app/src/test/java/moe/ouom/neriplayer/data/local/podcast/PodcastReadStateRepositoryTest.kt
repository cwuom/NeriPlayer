package moe.ouom.neriplayer.data.local.podcast

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PodcastReadStateRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo = PodcastReadStateRepository.getInstance(context)

    @Before
    fun setUp() {
        context.getSharedPreferences("netease_podcast_read_states", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        repo.selectAccount("podcast-read-state-test")
    }

    @Test
    fun staleMetadataDoesNotLowerBaselineOrConsumeFutureUnreadEpisodes() {
        val initial = radio(programCount = 100)
        val viewedIds = (1L..30L).toList()
        repo.refresh(listOf(initial))

        repo.markRead(radio(programCount = 101), viewedIds)
        assertEquals(101, repo.states.value.getValue(initial.id).programCount)

        repo.markRead(radio(programCount = 100), viewedIds)
        assertEquals(101, repo.states.value.getValue(initial.id).programCount)
        assertEquals(viewedIds.toSet(), repo.states.value.getValue(initial.id).viewedProgramIds)

        repo.markRead(radio(programCount = 110), viewedIds)
        assertEquals(101, repo.states.value.getValue(initial.id).programCount)
        assertEquals(mapOf(initial.id to 9), repo.refresh(listOf(radio(programCount = 110))))
    }

    private fun radio(programCount: Int) = NeteasePodcastRadio(
        id = 1L,
        name = "Test podcast",
        programCount = programCount
    )
}
