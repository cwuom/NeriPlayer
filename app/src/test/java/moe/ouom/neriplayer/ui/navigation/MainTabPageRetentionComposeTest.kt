package moe.ouom.neriplayer.ui.navigation

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class MainTabPageRetentionComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var selected by mutableStateOf(HOME)
    private var dark by mutableStateOf(false)
    private var accent by mutableStateOf(Color.Red)
    private var quiet = true
    private lateinit var transition: MainTabLayerTransitionState
    private val probes = mutableMapOf<String, PageProbe>()
    private var source by mutableStateOf("youtube")
    private var tabTakenAway by mutableStateOf(false)
    private val searches = mutableListOf<String>()

    @Test
    fun `a kept page survives a switch without being rebuilt or recomposed`() {
        show(MainTabRetention(keepsHiddenPages = true))
        val composedOnce = probe(HOME).compositions

        switchTo(EXPLORE)
        composeRule.onNodeWithTag(HOME).assertIsNotDisplayed()
        composeRule.onNodeWithTag(EXPLORE).assertIsDisplayed()
        assertEquals("离开的页面应当还在", 0, probe(HOME).disposals)
        assertFalse(probe(HOME).onScreen)
        assertEquals(Lifecycle.State.STARTED, probe(HOME).owner.lifecycle.currentState)

        switchTo(HOME)
        composeRule.onNodeWithTag(HOME).assertIsDisplayed()
        assertEquals(1, probe(HOME).instances)
        assertTrue(probe(HOME).onScreen)
        assertEquals(Lifecycle.State.RESUMED, probe(HOME).owner.lifecycle.currentState)
        assertEquals("切换只该改动可见性，页面内容不重组", composedOnce, probe(HOME).compositions)
    }

    @Test
    fun `without retention a page is disposed and comes back from saved state`() {
        show(MainTabRetention())
        composeRule.runOnIdle { probe(HOME).saved.value = 7 }

        switchTo(EXPLORE)
        assertEquals(1, probe(HOME).disposals)

        switchTo(HOME)
        assertEquals(2, probe(HOME).instances)
        assertEquals(7, probe(HOME).saved.value)
        assertEquals("重建的页面第一帧要知道自己是恢复出来的", listOf(false, true), probe(HOME).restoredOnFirstFrame)
    }

    @Test
    fun `changing colours drops the hidden pages but keeps their state`() {
        show(MainTabRetention(keepsHiddenPages = true))
        composeRule.runOnIdle { probe(HOME).saved.value = 3 }
        switchTo(EXPLORE)
        val hiddenCompositions = probe(HOME).compositions

        composeRule.runOnIdle { dark = true }
        composeRule.waitForIdle()
        assertEquals(1, probe(HOME).disposals)
        assertEquals("看不见的页面不该为新配色重算", hiddenCompositions, probe(HOME).compositions)
        assertEquals("正在看的页面不能被拆掉", 0, probe(EXPLORE).disposals)

        switchTo(HOME)
        assertEquals(3, probe(HOME).saved.value)
    }

    @Test
    fun `a new song colour leaves hidden pages alone until they are shown`() {
        show(MainTabRetention(keepsHiddenPages = true, prewarmRoutes = listOf(HOME, EXPLORE)))
        idleFor(5_000L)
        val builtAhead = probe(EXPLORE).compositions

        composeRule.runOnIdle { accent = Color.Blue }
        idleFor(5_000L)
        assertEquals("正在看的页面要跟上新颜色", Color.Blue, probe(HOME).primary)
        assertEquals("换歌不该拆掉藏着的页面", 0, probe(EXPLORE).disposals)
        assertEquals(1, probe(EXPLORE).instances)
        assertEquals("藏着的页面不该为新颜色重算", builtAhead, probe(EXPLORE).compositions)

        switchTo(EXPLORE)
        assertEquals("切过去就要换上新颜色", Color.Blue, probe(EXPLORE).primary)
        assertEquals(1, probe(EXPLORE).instances)
    }

    @Test
    fun `unvisited pages are built ahead only while nobody touches the screen`() {
        quiet = false
        show(MainTabRetention(keepsHiddenPages = true, prewarmRoutes = listOf(HOME, EXPLORE)))
        idleFor(5_000L)
        assertFalse("用户还在操作时不该动手", EXPLORE in probes)

        quiet = true
        idleFor(5_000L)
        assertEquals(1, probe(EXPLORE).instances)
        composeRule.onNodeWithTag(EXPLORE).assertIsNotDisplayed()

        switchTo(EXPLORE)
        assertEquals("预先搭好的页面应当直接接手", 1, probe(EXPLORE).instances)
        composeRule.onNodeWithTag(EXPLORE).assertIsDisplayed()
    }

    @Test
    fun `pages given up under memory pressure are built again only once memory has recovered`() {
        show(MainTabRetention(keepsHiddenPages = true, prewarmRoutes = listOf(HOME, EXPLORE)))
        idleFor(5_000L)
        assertEquals(1, probe(EXPLORE).instances)

        reportLowMemory(true)
        composeRule.runOnIdle { composeRule.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) }
        idleFor(45_000L)
        assertEquals(1, probe(EXPLORE).disposals)
        assertEquals("刚腾出来的内存不能马上又占回去", 1, probe(EXPLORE).instances)

        reportLowMemory(false)
        idleFor(35_000L)
        assertEquals(2, probe(EXPLORE).instances)
    }

    @Test
    fun `a hidden page stops searching by itself once its tab is taken away`() {
        composeRule.setContent {
            transition = rememberMainTabLayerTransitionState(HOME)
            val exploreOffline = tabTakenAway
            MainTabLayerHost(
                selectedRoute = selected,
                transitionState = transition,
                modifier = Modifier.fillMaxSize(),
                retention = MainTabRetention(keepsHiddenPages = true),
                isQuiet = { false }
            ) { route -> if (route == EXPLORE) SearchingPage(offline = exploreOffline) }
        }
        switchTo(EXPLORE)
        switchTo(HOME)
        idleFor(1_000L)
        composeRule.runOnIdle { source = "bilibili" }
        idleFor(1_000L)
        assertEquals("留在后面的页面还会自己搜索", listOf("youtube", "bilibili"), searches)

        composeRule.runOnIdle {
            source = "netease"
            tabTakenAway = true
        }
        idleFor(1_000L)
        assertEquals(listOf("youtube", "bilibili"), searches)

        composeRule.runOnIdle { tabTakenAway = false }
        idleFor(1_000L)
        assertEquals("标签回来后接着搜", listOf("youtube", "bilibili", "netease"), searches)
    }

    /** 和探索页一样：断网时整页换掉，换了来源会等一下再搜 */
    @Composable
    private fun SearchingPage(offline: Boolean) {
        if (offline) return
        LaunchedEffect(source) {
            delay(300L)
            searches += source
        }
    }

    private fun reportLowMemory(low: Boolean) {
        val manager = composeRule.activity.getSystemService(ActivityManager::class.java)
        shadowOf(manager).setMemoryInfo(ActivityManager.MemoryInfo().apply { lowMemory = low })
    }

    private fun show(retention: MainTabRetention) {
        composeRule.setContent {
            MaterialTheme(if (dark) darkColorScheme() else lightColorScheme(primary = accent)) {
                transition = rememberMainTabLayerTransitionState(HOME)
                MainTabLayerHost(
                    selectedRoute = selected,
                    transitionState = transition,
                    modifier = Modifier.fillMaxSize(),
                    retention = retention,
                    isQuiet = { quiet }
                ) { route -> Page(route) }
            }
        }
        composeRule.waitForIdle()
    }

    private fun switchTo(route: String) {
        composeRule.runOnIdle { selected = route }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(listOf(route), transition.visibleRoutes) }
    }

    private fun idleFor(millis: Long) {
        repeat((millis / STEP_MS).toInt()) {
            composeRule.mainClock.advanceTimeBy(STEP_MS)
            composeRule.waitForIdle()
        }
    }

    private fun probe(route: String): PageProbe = probes.getValue(route)

    @Composable
    private fun Page(route: String) {
        val probe = probes.getOrPut(route, ::PageProbe)
        val saved = rememberSaveable { mutableStateOf(0) }
        val restored = rememberMainTabSceneRestoredEntry()
        remember { probe.instances++ }
        DisposableEffect(probe) {
            probe.restoredOnFirstFrame += restored
            onDispose { probe.disposals++ }
        }
        PresenceProbe(probe)
        SideEffect { probe.saved = saved }
        Box(Modifier.fillMaxSize().testTag(route)) { PageBody(probe) }
    }

    @Composable
    private fun PageBody(probe: PageProbe) {
        val primary = MaterialTheme.colorScheme.primary
        SideEffect {
            probe.compositions++
            probe.primary = primary
        }
        Text(primary.toString())
    }

    @Composable
    private fun PresenceProbe(probe: PageProbe) {
        val onScreen = LocalPageOnScreen.current
        val owner = LocalLifecycleOwner.current
        SideEffect {
            probe.onScreen = onScreen
            probe.owner = owner
        }
    }

    private class PageProbe {
        var instances = 0
        var disposals = 0
        var compositions = 0
        var onScreen = false
        var primary = Color.Unspecified
        val restoredOnFirstFrame = mutableListOf<Boolean>()
        lateinit var owner: LifecycleOwner
        lateinit var saved: androidx.compose.runtime.MutableState<Int>
    }

    private companion object {
        const val HOME = "home"
        const val EXPLORE = "explore"
        const val STEP_MS = 250L
    }
}
