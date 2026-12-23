package moe.ouom.neriplayer.ui.screen.tab.explore

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ExploreBrowseEffectTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var onScreen by mutableStateOf(false)
    private var account by mutableStateOf("first")
    private val browsed = mutableListOf<String>()

    @Test
    fun `a page built ahead goes online only once it is seen`() {
        composeRule.setContent {
            CompositionLocalProvider(LocalPageOnScreen provides onScreen) {
                ExploreBrowseEffect(true, SEARCH_SOURCE, "catalog", account) { browsed += account }
            }
        }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), browsed)

        change { onScreen = true }
        change { onScreen = false }
        change { onScreen = true }
        assertEquals("coming back does not load again", listOf("first"), browsed)

        change { onScreen = false }
        change { account = "second" }
        assertEquals(listOf("first"), browsed)
        change { onScreen = true }
        assertEquals(listOf("first", "second"), browsed)
    }

    private fun change(block: () -> Unit) {
        composeRule.runOnIdle(block)
        composeRule.waitForIdle()
    }

    private companion object {
        val SEARCH_SOURCE = SearchSource.YOUTUBE_MUSIC
    }
}
