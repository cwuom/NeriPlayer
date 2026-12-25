package moe.ouom.neriplayer.ui.tv.shell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.tv.collection.TvCollection
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 车机上看歌词时整页会被换掉，回来时每一页还要是离开时的样子 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class TvPageStatesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val album = TvPage.Songs(TvCollection.Songs("album", "Slow Orbit", emptyList()))
    private val navigator = TvNavigator(mutableStateOf(TvSection.Search))
    private var pagesShown by mutableStateOf(true)
    private var words = 0
    private var type: (Int) -> Unit = {}

    @Before
    fun showPages() {
        rule.setContent {
            val states = rememberTvPageStates()
            val bar = remember { FocusRequester() }
            val entry = remember { TvPageEntry() }
            if (pagesShown) TvPageHost(navigator, bar, entry, 0, { false }, Modifier, states) {
                var text by rememberSaveable { mutableIntStateOf(0) }
                words = text
                type = { value -> text = value }
            }
        }
    }

    private fun change(action: () -> Unit) {
        rule.runOnIdle(action)
        rule.waitForIdle()
    }

    private fun lookAtTheLyrics(meanwhile: () -> Unit = {}) {
        change { pagesShown = false }
        change(meanwhile)
        change { pagesShown = true }
    }

    @Test
    fun theSearchIsStillThereAfterLookingAtTheLyrics() {
        change { type(7) }
        lookAtTheLyrics()
        assertEquals(7, words)
    }

    @Test
    fun aClosedAlbumStartsFromTheTopTheNextTime() {
        change { navigator.open(album) }
        change { type(9) }
        lookAtTheLyrics(meanwhile = { navigator.back() })
        change { navigator.open(album) }
        assertEquals(0, words)
    }
}
