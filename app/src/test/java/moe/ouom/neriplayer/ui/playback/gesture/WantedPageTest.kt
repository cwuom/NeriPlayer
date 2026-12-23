package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.mod.broker.ModPage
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

    private val wanted = MutableStateFlow<ModPage?>(null)
    private val player = mutableStateOf(false)
    private val lyrics = mutableStateOf(false)
    private val queue = mutableStateOf(false)

    private fun ask(page: ModPage) {
        wanted.value = page
        composeRule.waitForIdle()
    }

    @Test
    fun `the player opens on the page that was asked for`() {
        composeRule.setContent { OpenWantedPage(player, lyrics, wanted) }
        composeRule.waitForIdle()
        assertFalse(player.value)
        ask(ModPage.Lyrics)
        assertTrue(player.value && lyrics.value)
        assertNull("done", wanted.value)
        ask(ModPage.Player)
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
        ask(ModPage.Queue)
        assertTrue(player.value && queue.value)
        assertNull(wanted.value)

        queue.value = false
        hasCover = true
        ask(ModPage.Cover)
        assertEquals(listOf("cover"), opened)
        assertNull(wanted.value)

        hasCover = false
        ask(ModPage.Cover)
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
}
