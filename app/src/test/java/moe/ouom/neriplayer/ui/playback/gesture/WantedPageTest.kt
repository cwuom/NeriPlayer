package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.mod.broker.AppPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WantedPageTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val wanted = MutableStateFlow<AppPage?>(null)
    private val player = mutableStateOf(false)
    private val lyrics = mutableStateOf(false)
    private val queue = mutableStateOf(false)

    private fun ask(page: AppPage) {
        wanted.value = page
        composeRule.waitForIdle()
    }

    @Test
    fun `the player opens on the page that was asked for`() {
        composeRule.setContent { OpenWantedPage(player, lyrics, wanted) }
        composeRule.waitForIdle()
        assertFalse(player.value)
        ask(AppPage.Lyrics)
        assertTrue(player.value && lyrics.value)
        assertNull("done", wanted.value)
        ask(AppPage.Player)
        assertTrue(player.value && !lyrics.value)
        assertNull(wanted.value)
    }

    @Test
    fun `the cover and the queue open once the player shows them`() {
        val opened = mutableListOf<String>()
        var hasCover = false
        composeRule.setContent {
            OpenWantedPage(player, lyrics, wanted)
            OpenWantedQueue(queue, wanted)
            OpenWantedCover("cover", wanted) { hasCover.also { if (it) opened += "cover" } }
        }
        ask(AppPage.Queue)
        assertTrue(player.value && queue.value)
        assertNull(wanted.value)

        queue.value = false
        hasCover = true
        ask(AppPage.Cover)
        assertEquals(listOf("cover"), opened)
        assertNull(wanted.value)

        hasCover = false
        ask(AppPage.Cover)
        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.waitForIdle()
        assertNull("it does not pop up later", wanted.value)
        assertEquals(listOf("cover"), opened)
        assertFalse(queue.value)
    }

    @Test
    fun `nothing is watched without mods`() {
        composeRule.setContent {
            OpenWantedPage(player, lyrics)
            OpenWantedCover("cover") { true }
            OpenWantedQueue(queue)
        }
        composeRule.waitForIdle()
        assertFalse(player.value || queue.value)
    }

    /** 同一张专辑的两首歌封面相同，打开的要是现在这一首的 */
    @Test
    fun `the cover that opens belongs to the song that plays now`() {
        val song = mutableStateOf("first")
        val opened = mutableListOf<String>()
        composeRule.setContent {
            val playing = song.value
            OpenWantedCover("same cover", wanted) { opened += playing; true }
        }
        composeRule.waitForIdle()
        song.value = "second"
        composeRule.waitForIdle()
        ask(AppPage.Cover)
        assertEquals(listOf("second"), opened)
    }
}
