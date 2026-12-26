package moe.ouom.neriplayer.ui.bigscreen.shell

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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 车机上看歌词时整页会被换掉，回来时每一页还要是离开时的样子 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class BigPageStatesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val album = BigPage.Songs(BigCollection.Songs("album", "Slow Orbit", emptyList()))
    private val navigator = BigNavigator(mutableStateOf(BigSection.Search))
    private var pagesShown by mutableStateOf(true)
    private var words = 0
    private var stores: ViewModelStoreOwner? = null
    private var type: (Int) -> Unit = {}

    @Before
    fun showPages() {
        rule.setContent {
            val states = rememberBigPageStates()
            val bar = remember { FocusRequester() }
            val entry = remember { BigPageEntry() }
            if (pagesShown) BigPageHost(navigator, bar, entry, 0, { false }, Modifier, states) {
                var text by rememberSaveable { mutableIntStateOf(0) }
                words = text
                stores = LocalViewModelStoreOwner.current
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

    class Script : ViewModel() {
        var stopped = false

        override fun onCleared() {
            stopped = true
        }
    }

    private fun script() = ViewModelProvider(stores!!)[Script::class.java]

    /** 模组页退出去就停下它的脚本，看一眼歌词不算退出 */
    @Test
    fun aModPageKeepsItsScriptUntilItIsClosed() {
        val page = BigPage.Mod(ModPageLink("a.b", ModPageTarget("report")))
        change { navigator.open(page) }
        val first = script()
        lookAtTheLyrics()
        assertSame(first, script())
        assertFalse(first.stopped)
        change { navigator.back() }
        assertTrue(first.stopped)
        change { navigator.open(page) }
        assertNotSame(first, script())
    }
}
