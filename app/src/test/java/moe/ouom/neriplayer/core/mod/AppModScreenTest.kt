package moe.ouom.neriplayer.core.mod

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.mod.broker.ModRemoval
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModProgress
import moe.ouom.neriplayer.mod.dialog.ModProgressStep
import moe.ouom.neriplayer.mod.hook.ModRefusal
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class AppModScreenTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val screen = AppModScreen(context)
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun shown() = screen.ask.value
    private fun song(name: String) = SongItem(1, name, "周杰伦", "", 0, 0, null)

    @Test
    fun oneDialogAtATime() = runTest(dispatcher) {
        val first = async { screen.ask("a", ModDialog("first")) }
        val second = async { screen.ask("b", ModDialog("second")) }
        assertEquals("a" to "first", shown()?.let { it.modName to it.dialog.title })
        shown()?.reply(JsonPrimitive(1))
        assertEquals(JsonPrimitive(1), first.await())
        assertEquals("b" to "second", shown()?.let { it.modName to it.dialog.title })
        shown()?.reply(null)
        assertNull(second.await())
        assertNull(shown())
    }

    @Test
    fun aPermissionQuestionWaitsForTheDialogBeforeIt() = runTest(dispatcher) {
        val question = ModConsent(InstalledMod(ModManifest("a.b", ModKind.Neri, "Test"), ""), ModWish.Permission(ModPermission.Volume), "", false)
        val dialog = async { screen.ask("a", ModDialog("first")) }
        val asking = async { screen.consent(question) }
        assertNull(screen.consent.value)
        shown()?.reply(null)
        assertSame(question, screen.consent.value?.question)
        screen.consent.value?.reply(ModConsentAnswer.Allow)
        assertEquals(ModConsentAnswer.Allow, asking.await())
        val ignored = async { screen.consent(question) }
        advanceTimeBy(60_001L)
        assertNull("nobody answered", screen.consent.value)
        assertEquals(ModConsentAnswer.Deny, ignored.await())
        assertNull(dialog.await())
    }

    @Test
    fun aDialogLeavesWithItsMod() = runTest(dispatcher) {
        val asking = async { screen.ask("a", ModDialog("first")) }
        asking.cancel()
        assertNull(shown())
    }

    @Test
    fun refusalsAreMentionedOnceInAWhileHoweverManyThereAre() {
        screen.refused(ModRefusal("mod", ModHook.BeforePlay, "nobody was looking"), now = 9_000L)
        val mentioned = (10_000L..20_000L step 1_000L).filter { screen.mayMention(ModHook.BeforePlay, it) }
        assertEquals(listOf(10_000L, 14_000L, 18_000L), mentioned)
        assertTrue("downloads are counted on their own", screen.mayMention(ModHook.BeforeDownload, 18_500L))
    }

    @Test
    fun progressStaysUntilItIsOver() = runTest(dispatcher) {
        fun progress(title: String) =
            ModProgress(title, icon = null, cancel = "", ModManifest("com.example.dlg", ModKind.Neri, "我的模组"), ModProgressStep(null, ""))

        fun titles() = screen.working.value.map { it.progress.title }
        val first = async { screen.progress("a", progress("first")) }
        val second = async { screen.progress("b", progress("second")) }
        assertEquals(listOf("first", "second"), titles())
        screen.working.value.last().cancel()
        second.await()
        assertEquals(listOf("first"), titles())
        first.cancel()
        assertEquals(emptyList<String>(), titles())
    }

    @Test
    fun aRemovalShowsWhatGoesAndWhere() = runTest(dispatcher) {
        val asking = async { screen.confirmRemoval("a", ModRemoval("网易云音乐", "跑步", listOf(song("晴天"), song("稻香")))) }
        val dialog = shown()!!.dialog
        assertEquals("从「跑步」移出 2 首歌？", dialog.title)
        assertTrue(dialog.message, "网易云音乐" in dialog.message)
        assertEquals(listOf("晴天 - 周杰伦", "稻香 - 周杰伦"), shown()?.lines)
        shown()?.reply(JsonPrimitive(true))
        assertTrue(asking.await())
        val refused = async { screen.confirmRemoval("a", ModRemoval("网易云音乐", null, listOf(song("晴天")))) }
        assertEquals("取消喜欢这首歌？", shown()?.dialog?.title)
        shown()?.reply(null)
        assertFalse(refused.await())
        val several = async { screen.confirmRemoval("a", ModRemoval("网易云音乐", null, List(3) { song("$it") })) }
        assertEquals("取消喜欢这 3 首歌？", shown()?.dialog?.title)
        several.cancel()
    }

    @Test
    fun aPageOpensOnlyAfterTheAddressWasSeen() = runTest(dispatcher) {
        val address = "https://example.org/a?b=1"
        val refused = async { screen.open("a", address) }
        assertEquals("the whole address is shown", address, shown()?.dialog?.message)
        shown()?.reply(null)
        assertFalse(refused.await())
        assertNull(shadowOf(context).nextStartedActivity)
        val agreed = async { screen.open("a", address) }
        shown()?.reply(JsonPrimitive(true))
        assertTrue(agreed.await())
        val intent = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW to address, intent.action to intent.dataString)
    }

    @Test
    fun thePageOpensWhereTheUserIs() {
        val opened = mutableListOf<String>()
        fun open(page: String) {
            screen.openPage("a.b", ModPageTarget(page))
            shadowOf(Looper.getMainLooper()).idle()
        }
        open("nobody listens")
        val app = screen.onOpenPage { opened += "app ${it.modId} ${it.target.page}" }
        open("one")
        val editor = screen.onOpenPage { opened += "editor ${it.target.page}" }
        open("two")
        editor.close()
        open("three")
        app.close()
        open("four")
        assertEquals(listOf("app a.b one", "editor two", "app a.b three"), opened)
    }

    @Test
    fun theButtonNextToAMessageDoesWhatItSays() = runTest(dispatcher) {
        val opened = mutableListOf<ModPageLink>()
        val app = screen.onOpenPage(opened::add)
        screen.follow(ModAction("a.b", page = "buy", params = """{"id":"7"}"""), "Demo")
        screen.follow(ModAction("a.b", page = "help"), "Demo")
        shadowOf(Looper.getMainLooper()).idle()
        val params = JsonObject(mapOf("id" to JsonPrimitive("7")))
        assertEquals(listOf(ModPageLink("a.b", ModPageTarget("buy", params)), ModPageLink("a.b", ModPageTarget("help"))), opened)
        app.close()

        screen.follow(ModAction("a.b", login = true), "Demo")
        assertEquals("a.b", screen.signingIn.value)

        val page = async { screen.follow(ModAction("a.b", url = "https://example.org/buy"), "Demo") }
        assertEquals("the address is shown first", "Demo" to "https://example.org/buy", shown()?.let { it.modName to it.dialog.message })
        shown()?.reply(null)
        page.await()
    }

    @Test
    fun aButtonWithoutWordsIsNamedAfterWhatItDoes() {
        assertEquals("开通", screen.titleOf(ModAction("a.b", title = "开通", page = "buy")))
        val names = listOf(ModAction("a.b", login = true), ModAction("a.b", page = "buy")).map(screen::titleOf)
        assertEquals(2, names.filter(String::isNotBlank).toSet().size)
    }
}
