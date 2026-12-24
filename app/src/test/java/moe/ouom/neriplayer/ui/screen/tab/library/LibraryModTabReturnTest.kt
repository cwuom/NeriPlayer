package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.ui.component.common.keepPagerOnTabAcrossReorder
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 从模组的歌单返回时媒体库重新搭一遍，模组的标签比内置的晚几帧才有 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LibraryModTabReturnTest {
    @get:Rule
    val rule = createComposeRule()

    private val builtIn = listOf(LibraryTab.LOCAL, LibraryTab.FAVORITE, LibraryTab.NETEASE)
    private val music = LibraryTab.Mod("qq.music")
    private var selected by mutableStateOf<LibraryTab?>(music)
    private var tabs by mutableStateOf(order(builtIn + music, loaded = true))
    private var inPlaylist by mutableStateOf(false)
    private lateinit var pager: PagerState
    private lateinit var scope: CoroutineScope

    private fun order(tabs: List<LibraryTab>, loaded: Boolean) = LibraryTabOrder(tabs, loaded, customized = false, save = { true }, reset = { true })

    /** 和媒体库外层一样：打开歌单时这一页拆掉，返回时用保存下来的状态重新搭 */
    @Composable
    private fun Library() {
        val holder = rememberSaveableStateHolder()
        if (!inPlaylist) holder.SaveableStateProvider("library") {
            val shown = tabs.tabs
            scope = rememberCoroutineScope()
            pager = rememberPagerState(libraryTabPageOf(shown, selected)) { shown.size }
            keepPagerOnTabAcrossReorder(pager, shown, holdTab = selected != null)
            LibraryPagerTabSync(pager, tabs, selected) { selected = it }
            HorizontalPager(pager, Modifier.testTag("pages")) { Text(shown[it].storageKey, Modifier.fillMaxSize()) }
        }
    }

    private fun openPlaylistAndComeBack() {
        rule.setContent { Library() }
        rule.runOnIdle { inPlaylist = true }
        rule.runOnIdle {
            tabs = order(builtIn, loaded = false)
            inPlaylist = false
        }
        rule.waitForIdle()
    }

    @Test
    fun `coming back from a mod playlist stays on the tab of the mod`() {
        openPlaylistAndComeBack()
        assertEquals("a tab that is not there yet is not a choice", music, selected)

        rule.runOnIdle { tabs = order(builtIn + music, loaded = true) }
        rule.waitForIdle()

        assertEquals(music, selected)
        assertEquals(music, tabs.tabs[pager.currentPage])
    }

    /** 模组的标签一直不来的时候，用户先去了别处，它再出现也不能把人拉走 */
    private fun leavesWhileWaiting(leave: () -> Unit) {
        openPlaylistAndComeBack()
        leave()
        rule.waitForIdle()
        assertEquals(LibraryTab.FAVORITE, selected)
        rule.runOnIdle { tabs = order(builtIn + music, loaded = true) }
        rule.waitForIdle()
        assertEquals(LibraryTab.FAVORITE, selected)
        assertEquals(LibraryTab.FAVORITE, tabs.tabs[pager.currentPage])
    }

    @Test
    fun `another tab swiped to while waiting is kept`() = leavesWhileWaiting {
        assertEquals("the page of the mod was the last one", LibraryTab.NETEASE, tabs.tabs[pager.currentPage])
        rule.onNodeWithTag("pages").performTouchInput { swipeRight() }
    }

    @Test
    fun `another tab tapped while waiting is kept`() = leavesWhileWaiting {
        rule.runOnIdle { tabs.open(1, pager, scope) { selected = it } }
    }

    /** 刚打开应用时用户排的顺序还没读出来，这时已经滑到了别处 */
    @Test
    fun `a swipe before the first order is known is kept`() {
        selected = null
        tabs = order(builtIn, loaded = false)
        rule.setContent { Library() }
        rule.onNodeWithTag("pages").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals(LibraryTab.FAVORITE, selected)
        rule.runOnIdle { tabs = order(listOf(LibraryTab.NETEASE, LibraryTab.LOCAL, LibraryTab.FAVORITE), loaded = true) }
        rule.waitForIdle()
        assertEquals(LibraryTab.FAVORITE, selected)
        assertEquals(LibraryTab.FAVORITE, tabs.tabs[pager.currentPage])
    }

    @Test
    fun `a mod that is gone leaves the first tab open`() {
        openPlaylistAndComeBack()

        rule.runOnIdle { tabs = order(builtIn, loaded = true) }
        rule.waitForIdle()

        assertEquals(LibraryTab.LOCAL, selected)
        assertEquals(LibraryTab.LOCAL, tabs.tabs[pager.currentPage])
    }

    /** 排在第一位时分页不用挪，页码一直是 0 */
    @Test
    fun `a first tab that goes away does not pull the user back later`() {
        tabs = order(listOf<LibraryTab>(music) + builtIn, loaded = true)
        rule.setContent { Library() }
        rule.runOnIdle { tabs = order(builtIn, loaded = true) }
        rule.waitForIdle()
        assertEquals(LibraryTab.LOCAL, selected)

        rule.runOnIdle { tabs = order(listOf<LibraryTab>(music) + builtIn, loaded = true) }
        rule.waitForIdle()
        assertEquals("the user stays where the page went", LibraryTab.LOCAL, selected)
        assertEquals(LibraryTab.LOCAL, tabs.tabs[pager.currentPage])
    }

    @Test
    fun `a tab in the middle that goes away opens the first one`() {
        tabs = order(listOf(LibraryTab.LOCAL, music, LibraryTab.FAVORITE), loaded = true)
        rule.setContent { Library() }
        rule.runOnIdle { tabs = order(listOf(LibraryTab.LOCAL, LibraryTab.FAVORITE), loaded = true) }
        rule.waitForIdle()
        assertEquals(LibraryTab.LOCAL, selected)
        assertEquals(LibraryTab.LOCAL, tabs.tabs[pager.currentPage])
    }

    /** 国内和海外的标签不一样，用户选的地区读出来之前不能算数 */
    @Test
    fun `a built in tab that is not known yet is not given up`() {
        selected = LibraryTab.NETEASE
        rule.setContent { Library() }
        rule.runOnIdle { inPlaylist = true }
        rule.runOnIdle {
            tabs = order(listOf(LibraryTab.LOCAL, LibraryTab.FAVORITE), loaded = false)
            inPlaylist = false
        }
        rule.waitForIdle()
        assertEquals(LibraryTab.NETEASE, selected)
        rule.runOnIdle { tabs = order(builtIn, loaded = true) }
        rule.waitForIdle()
        assertEquals(LibraryTab.NETEASE, selected)
        assertEquals(LibraryTab.NETEASE, tabs.tabs[pager.currentPage])
    }
}
