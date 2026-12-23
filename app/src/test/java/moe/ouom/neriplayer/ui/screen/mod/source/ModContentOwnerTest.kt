package moe.ouom.neriplayer.ui.screen.mod.source

import android.app.Application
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
import org.junit.Assert.assertTrue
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
        val seen = mutableStateListOf<Boolean>()
        val tester = StateRestorationTester(rule)
        tester.setContent { seen += rememberSameSignIn("a.b", "playlist:1", fake.mods) }
        fun latest() = rule.runOnIdle { seen.last() }
        assertTrue("nothing is known yet", latest())
        fake.installed.value = listOf(mine)
        assertTrue(latest())
        fake.installed.value = listOf(mine.copy(accountAt = 5L, sha256 = "2"))
        assertTrue("renewed and updated", latest())
        fake.installed.value = listOf(mine.copy(signedInAt = 2L))
        assertEquals(false, latest())
        tester.emulateSavedInstanceStateRestore()
        assertEquals("the page still belongs to the first one", false, latest())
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
