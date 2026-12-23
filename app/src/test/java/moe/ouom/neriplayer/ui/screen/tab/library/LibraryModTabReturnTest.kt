package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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

    private fun order(tabs: List<LibraryTab>, loaded: Boolean, returning: Boolean = false) =
        LibraryTabOrder(tabs, loaded, customized = false, returning = { returning }, save = { true }, reset = { true })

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
            HorizontalPager(pager) { Text(shown[it].storageKey) }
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

    @Test
    fun `a mod that is gone leaves the first tab open`() {
        openPlaylistAndComeBack()

        rule.runOnIdle { tabs = order(builtIn, loaded = true) }
        rule.waitForIdle()

        assertEquals(LibraryTab.LOCAL, selected)
        assertEquals(LibraryTab.LOCAL, tabs.tabs[pager.currentPage])
    }

    @Test
    fun `a mod that is starting again gets its place back`() {
        rule.setContent { Library() }
        rule.runOnIdle { tabs = order(builtIn, loaded = true, returning = true) }
        rule.waitForIdle()
        assertEquals("it is only gone for a moment", music, selected)

        rule.runOnIdle { tabs = order(builtIn + music, loaded = true) }
        rule.waitForIdle()
        assertEquals(music, selected)
        assertEquals(music, tabs.tabs[pager.currentPage])
    }

    @Test
    fun `turning the page while waiting is a choice`() {
        rule.setContent { Library() }
        rule.runOnIdle { tabs = order(builtIn, loaded = true, returning = true) }
        rule.runOnIdle { scope.launch { pager.animateScrollToPage(1) } }
        rule.waitForIdle()
        assertEquals(LibraryTab.FAVORITE, selected)

        rule.runOnIdle { tabs = order(builtIn + music, loaded = true) }
        rule.waitForIdle()
        assertEquals("the mod coming back does not pull the user away", LibraryTab.FAVORITE, selected)
        assertEquals(LibraryTab.FAVORITE, tabs.tabs[pager.currentPage])
    }

    @Test
    fun `a mod that does not start in time leaves the first tab open`() {
        rule.setContent { Library() }
        rule.runOnIdle { tabs = order(builtIn, loaded = true, returning = true) }
        rule.waitForIdle()
        rule.runOnIdle { tabs = order(builtIn, loaded = true) }
        rule.waitForIdle()
        assertEquals(LibraryTab.LOCAL, selected)
    }
}
