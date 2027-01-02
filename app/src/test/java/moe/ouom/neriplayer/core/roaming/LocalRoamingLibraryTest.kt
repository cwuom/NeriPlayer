package moe.ouom.neriplayer.core.roaming

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingKind
import moe.ouom.neriplayer.data.roaming.RoamingScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class LocalRoamingLibraryTest {
    private val calm = TrackMood(listOf(MoodShare(MusicMood.Calm, 1f)), emptyList(), source = InsightSource.Local)
    private val songs = List(6) { SongItem(it.toLong(), "song $it", "artist", "album", 1L, 200_000L, null) }
    private val sources = MutableStateFlow(
        listOf(RoamingSource("local:1", "Own", songs.take(3)), RoamingSource("saved:netease:2", "Saved", songs.subList(2, 5)))
    )
    private val insights = MutableStateFlow(insightsFor(songs[0], songs[2], songs[3], played = listOf("played" to songs[5])))
    private val library = LocalRoamingLibrary(sources, insights)

    private fun insightsFor(vararg analyzed: SongItem, played: List<Pair<String, SongItem>> = emptyList()) = RoamingInsights(
        analyzed.associate { it.stableKey() to calm } + played.associate { it.first to calm }, played
    )

    private suspend fun ids(vararg chosen: String) = library.catalog(chosen.toSet()).first().tracks.map { it.song.id }

    @Test
    fun withoutAChoiceEverythingThatWasAnalyzedIsUsed() = runTest {
        assertEquals("the songs listened to are part of it", listOf(0L, 2L, 3L, 5L), ids())
    }

    @Test
    fun aChosenPlaylistLimitsTheSongs() = runTest {
        assertEquals(listOf(0L, 2L), ids("local:1"))
        assertEquals(listOf(2L, 3L), ids("saved:netease:2"))
        assertEquals("a song in both comes once", listOf(0L, 2L, 3L), ids("local:1", "saved:netease:2"))
    }

    @Test
    fun playlistsThatAreGoneNoLongerLimitAnything() = runTest {
        assertEquals(listOf(0L, 2L), ids("local:1", "local:deleted"))
        assertEquals(listOf(0L, 2L, 3L, 5L), ids("local:deleted"))
    }

    @Test
    fun comingBackShowsTheLastResultRightAway() = runTest {
        assertNull(library.latest(emptySet()))
        val shown = library.catalog(setOf("local:1")).first()
        assertSame(shown, library.latest(setOf("local:1")))
        assertSame("nothing changed while the page was closed", shown, library.catalog(setOf("local:1")).first())
        assertNull("another range is another list", library.latest(emptySet()))
    }

    @Test
    fun newsAboutOtherSongsChangesNothingHere() = runTest(UnconfinedTestDispatcher()) {
        val shown = Channel<RoamingCatalog<SongItem>>(Channel.UNLIMITED)
        backgroundScope.launch { library.catalog(setOf("local:1")).collect(shown::send) }
        val first = shown.receive()
        insights.value = insightsFor(songs[0], songs[2], songs[3], songs[4])
        // 两次之间至少歇一秒，这里等得比它久
        val unasked = withContext(Dispatchers.Default) { withTimeoutOrNull(1_500) { shown.receive() } }
        assertNull("the page is not drawn again for a song that is not in the chosen playlist", unasked)
        insights.value = insightsFor(songs[0], songs[1], songs[2], songs[3], songs[4])
        val next = shown.receive()
        assertEquals(listOf(0L, 1L, 2L), next.tracks.map { it.song.id })
        assertSame("songs that did not change are not sorted again", first.tracks.first(), next.tracks.first())
    }

    @Test
    fun theStationReadsTheSameSongs() = runTest {
        assertEquals(listOf(0L, 2L, 3L, 5L), library.current(emptySet()).tracks.map { it.song.id })
        assertEquals(listOf(2L, 3L), library.current(setOf("saved:netease:2")).tracks.map { it.song.id })
    }

    @Test
    fun aSongListedTwiceIsCountedOnce() = runTest {
        sources.value = listOf(RoamingSource("local:1", "Own", songs.take(3) + songs.take(2)))
        assertEquals(listOf(RoamingSourceCoverage("local:1", "Own", 2, 3, listOf(songs[1]))), library.coverage().first())
    }

    @Test
    fun everyPlaylistSaysWhatIsLeftToAnalyze() = runTest {
        assertEquals(
            listOf(
                RoamingSourceCoverage("local:1", "Own", 2, 3, listOf(songs[1])),
                RoamingSourceCoverage("saved:netease:2", "Saved", 2, 3, listOf(songs[4]))
            ),
            library.coverage().first()
        )
        insights.value = insightsFor(*songs.toTypedArray())
        assertEquals(listOf(3, 3), library.coverage().first().map { it.analyzed })
    }

    @Test
    fun theLastChoiceIsRemembered() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(RoamingChoice(), LocalRoamingMemory(context).choice.value)
        val chosen = RoamingChoice(RoamingFeeling.CALM, RoamingScene.STUDY, setOf(RoamingKind.Instrumental, RoamingKind.Genre("民谣")), setOf("local:1", "saved:netease:2"))
        LocalRoamingMemory(context).save(chosen)
        assertEquals(chosen, LocalRoamingMemory(context).choice.value)
        LocalRoamingMemory(context).save(RoamingChoice())
        assertEquals(RoamingChoice(), LocalRoamingMemory(context).choice.value)
    }
}
