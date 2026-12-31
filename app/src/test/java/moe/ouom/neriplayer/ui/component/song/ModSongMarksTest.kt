package moe.ouom.neriplayer.ui.component.song

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ModSongMarksTest {
    @get:Rule
    val rule = createComposeRule()

    private fun song(id: Long, disabled: String? = null) =
        SongItem(id, "song $id", "", "", 0L, 0L, null, modInfo = disabled?.let { ModSongInfo(disabled = it) })

    private val played = mutableListOf<Pair<List<Long>, Int>>()
    private val told = mutableListOf<String>()
    private val play = { songs: List<SongItem>, index: Int -> played += songs.map { it.id } to index; Unit }
    private val mixed = listOf(song(1), song(2, "gone"), song(3), song(4, "region"))

    @Test
    fun aSongThatCannotPlaySaysWhyAndNeverEntersTheQueue() {
        playOrExplain(mixed, 1, told::add, play)
        assertEquals(listOf("gone"), told)
        playOrExplain(mixed, 2, told::add, play)
        assertEquals(listOf(listOf(1L, 3L) to 1), played)
    }

    @Test
    fun playingEverythingStartsAtTheNextSongThatWorks() {
        playFrom(mixed, 1, told::add, play)
        playFrom(mixed, 3, told::add, play)
        assertEquals(listOf(listOf(1L, 3L) to 1, listOf(1L, 3L) to 1), played)
        playFrom(listOf(song(9, "all gone")), 0, told::add, play)
        assertEquals(listOf("all gone"), told)
        val clean = listOf(song(1), song(2))
        assertSame("a list without such songs is used as it is", clean, PlayableSongs(clean).songs)
    }

    @Test
    fun theWholeListStartsAtASongThatWorksAndIsNotDisliked() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        PlaybackDislikes.installed = PlaybackDislikes(
            flowOf(listOf(DislikeEntry(HeartbeatSongIdentity.identityKey(song(3)), DislikeKind.SONG, permanent = true))),
            flowOf(true), scope, record = { _, _ -> emptyList() }, queueIsShared = { false }, onReleased = { _, _ -> }
        )
        try {
            playWhole(listOf(song(1, "gone"), song(3), song(4)), shuffled = false, told::add, play)
            assertEquals("the first one cannot play, the second one is disliked", listOf(listOf(3L, 4L) to 1), played)
            playWhole(listOf(song(9, "all gone")), shuffled = true, told::add, play)
            assertEquals(listOf("all gone"), told)
        } finally {
            scope.cancel()
            PlaybackDislikes.installed = null
        }
    }

    @Test
    fun badgesStayReadableBehindALongTitle() {
        val title = "a very long title ".repeat(20).trim()
        rule.setContent { MaterialTheme { SongTitle(title, listOf(ModBadge("Live"), ModBadge("Hi-Res", "primary")), MaterialTheme.typography.titleMedium) } }
        rule.onNodeWithText("Live").assertIsDisplayed()
        rule.onNodeWithText("Hi-Res").assertIsDisplayed()
    }

    @Test
    fun unknownTonesFallBackToTheTextColor() {
        val colors = lightColorScheme()
        assertEquals(colors.primary, modToneColor("primary", colors))
        assertEquals(colors.error, modToneColor("error", colors))
        assertEquals(colors.onSurfaceVariant, modToneColor("shiny", colors))
        assertEquals(colors.onSurfaceVariant, modToneColor(null, colors))
    }
}
