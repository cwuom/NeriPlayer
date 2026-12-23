package moe.ouom.neriplayer.ui.screen.mod.source

import android.app.Application
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.emptyFlow
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

/** 页面开着的时候换了账号 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ModContentOwnerTest {
    @get:Rule
    val rule = createComposeRule()

    private val fake = FakeModPages()

    /** 编号一样的歌单在另一个账号里可能是别人的，不能凭打开时的资料就给出删除 */
    @Test
    fun aPageOpenedForAnotherAccountIsNoticed() {
        val mine = fake.mod().copy(accountName = "me", signedInAt = 1L)
        fake.installed.value = emptyList()
        val opened = ModPlaylist("a.b", "1", "My songs", description = "Private")
        val unknown = ModPlaylist("a.b", "1", "", editable = false)
        val seen = mutableStateListOf<ModPlaylist>()
        val tester = StateRestorationTester(rule)
        tester.setContent { seen += rememberStillOpen(opened, "playlist:1", fake.mods) }
        fun latest() = rule.runOnIdle { seen.last() }
        assertEquals("nothing is known yet", opened, latest())
        fake.installed.value = listOf(mine)
        assertEquals(opened, latest())
        fake.installed.value = listOf(mine.copy(accountAt = 5L, sha256 = "2"))
        assertEquals("renewed and updated", opened, latest())
        fake.installed.value = listOf(mine.copy(signedInAt = 2L))
        assertEquals(unknown, latest())
        tester.emulateSavedInstanceStateRestore()
        assertEquals("the page still belongs to the first one", unknown, latest())
    }

    /** 没登录时打开的是大家都能看的，登录以后名字还在 */
    @Test
    fun signingInKeepsTheNameOfWhatWasOpen() {
        val opened = ModPlaylist("a.b", "1", "Charts")
        fake.installed.value = listOf(fake.mod())
        var seen: ModPlaylist? = null
        rule.setContent { seen = rememberStillOpen(opened, "playlist:1", fake.mods) }
        rule.runOnIdle { assertEquals(opened, seen) }
        fake.installed.value = listOf(fake.mod().copy(accountName = "me", signedInAt = 1L))
        rule.runOnIdle { assertEquals(opened.copy(editable = false), seen) }
    }

    /** 从播放队列回来的页面是新开的，账号在这之前就换过了 */
    @Test
    fun comingBackFromTheQueueComparesWithWhoSawIt() {
        val opened = ModPlaylist("a.b", "1", "My songs")
        fake.installed.value = listOf(fake.mod().copy(accountName = "me", signedInAt = 2L))
        val seen = HashMap<String?, ModPlaylist>()
        rule.setContent {
            listOf("1", "2", "null", null).forEach { by -> key(by) { seen[by] = rememberStillOpen(opened, "playlist:1", fake.mods, by) } }
        }
        rule.runOnIdle {
            assertEquals(ModPlaylist("a.b", "1", "", editable = false), seen["1"])
            assertEquals("nothing is lost without a change", opened, seen["2"])
            assertEquals(opened.copy(editable = false), seen["null"])
            assertEquals(opened, seen[null])
        }
    }

    @Test
    fun theListsOfAnotherAccountAreNotDrawnForAMoment() {
        val catalog = mock(ModCatalog::class.java) { call -> if (call.method.name == "playlists") listOf(ModPlaylist("a.b", "1", "Mine")) else null }
        val vm = ModBrowseViewModel(catalog, mock(ModLists::class.java), emptyFlow(), mock(ModCollections::class.java))
        val request = ModBrowseRequest.Playlists("a.b")
        vm.show(request, "1/me")
        val seen = LinkedHashMap<String?, ModBrowseState>()
        rule.setContent { listOf("1/me", null, "1/you").forEach { seen[it] = vm.shownTo(it) } }
        rule.waitUntil(5_000) { seen["1/me"]?.playlists?.size == 1 }
        assertEquals("not known yet is not another one", 1, seen[null]?.playlists?.size)
        assertEquals(ModBrowseState(request, loading = true), seen["1/you"])
    }
}
