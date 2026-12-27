package moe.ouom.neriplayer.data.local.podcast

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PodcastReadStateRepositoryTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("podcast-test", Context.MODE_PRIVATE)
    private val repository = PodcastReadStateRepository(prefs)

    @Test
    fun aNewSubscriptionStartsWithNothingUnread() {
        repository.sync(listOf(radio(1, 100)))
        assertEquals(emptyMap<Long, Int>(), unread(radio(1, 100)))
        assertEquals("only what came out later counts", mapOf(1L to 3), unread(radio(1, 103)))
    }

    @Test
    fun syncingKeepsTheUpdatesUntilTheyAreRead() {
        repository.sync(listOf(radio(1, 100), radio(2, 5)))
        repository.sync(listOf(radio(1, 104), radio(2, 5)))
        assertEquals(mapOf(1L to 4), unread(radio(1, 104), radio(2, 5)))

        repository.markRead(listOf(radio(1, 104)))
        assertEquals(emptyMap<Long, Int>(), unread(radio(1, 104), radio(2, 5)))
    }

    @Test
    fun anOlderCountDoesNotBringReadEpisodesBack() {
        repository.sync(listOf(radio(1, 100)))
        repository.markRead(listOf(radio(1, 110)))
        repository.markRead(listOf(radio(1, 108)))
        assertEquals(emptyMap<Long, Int>(), unread(radio(1, 110)))
    }

    @Test
    fun removedEpisodesLowerTheCountSoTheNextOneIsNoticed() {
        repository.sync(listOf(radio(1, 100)))
        repository.sync(listOf(radio(1, 90)))
        assertEquals(mapOf(1L to 1), unread(radio(1, 91)))
    }

    @Test
    fun aPodcastSubscribedAgainStartsOver() {
        repository.sync(listOf(radio(1, 100)))
        repository.forget(1)
        repository.sync(listOf(radio(1, 150)))
        assertEquals(emptyMap<Long, Int>(), unread(radio(1, 150)))
    }

    @Test
    fun anotherAccountDoesNotClearTheUpdates() {
        repository.sync(listOf(radio(1, 100)))
        repository.sync(listOf(radio(2, 5)))
        repository.sync(listOf(radio(1, 104)))
        assertEquals("back on the first account", mapOf(1L to 4), unread(radio(1, 104)))
    }

    @Test
    fun countsSurviveARestartAndABrokenFileStartsEmpty() {
        repository.sync(listOf(radio(1, 100)))
        assertEquals(mapOf(1L to 100), PodcastReadStateRepository(prefs).seen.value)

        prefs.edit().putString("seen_program_counts", "{broken").commit()
        assertEquals(emptyMap<Long, Int>(), PodcastReadStateRepository(prefs).seen.value)
    }

    private fun unread(vararg radios: NeteasePodcastRadio) = podcastUnreadCounts(radios.toList(), repository.seen.value)

    private fun radio(id: Long, programCount: Int) = NeteasePodcastRadio(id = id, name = "Podcast $id", programCount = programCount)
}
