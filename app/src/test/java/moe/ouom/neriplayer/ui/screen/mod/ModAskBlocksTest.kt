package moe.ouom.neriplayer.ui.screen.mod

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.core.mod.AppModScreen
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModDialogButton
import moe.ouom.neriplayer.mod.dialog.ModDialogIcon
import moe.ouom.neriplayer.mod.dialog.ModDialogStyle
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.page.ButtonsBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.ModPaging
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.ui.screen.mod.ask.ModAskPhase
import moe.ouom.neriplayer.ui.screen.mod.ask.askColors
import moe.ouom.neriplayer.ui.screen.mod.ask.modNameLine
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.screen.mod.page.PageSongPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
class ModAskBlocksTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val screen = AppModScreen(ApplicationProvider.getApplicationContext<Application>())
    private val fake = FakeModPages(screen)
    private val owner = fake.mod().manifest
    private var round by mutableIntStateOf(0)

    private fun ready(vararg blocks: ModBlock) = ModPageState("", blocks.toList(), ready = true)
    private fun dialog(style: ModDialogStyle = ModDialogStyle.Box) = ModDialog("设置", "先选一下", style = style, owner = owner, page = fake.link.target)
    private fun text(id: Int) = rule.activity.getString(id)
    private val ok get() = rule.onNodeWithText(text(CoreCommonR.string.action_ok))

    private fun settle(millis: Long = 800) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        rule.waitForIdle()
    }

    /** 和真的一样从排队的地方进来 */
    private fun ask(dialog: ModDialog, state: ModPageState, player: PageSongPlayer? = null): Deferred<JsonElement?> {
        fake.state.value = state
        val answer = GlobalScope.async(start = CoroutineStart.UNDISPATCHED) { screen.ask(owner.name, dialog) }
        rule.setContent { MaterialTheme { CompositionLocalProvider(LocalPageSongPlayer provides player) { key(round) { ModAskHost(fake.mods) } } } }
        settle()
        return answer
    }

    /** 主线程不能停下来等：弹窗收尾也要用它，一直等不到时测试要自己失败 */
    private fun <T> answered(answer: Deferred<T>): T {
        val deadline = System.nanoTime() + 5_000_000_000L
        settle()
        while (!answer.isCompleted) {
            check(System.nanoTime() < deadline) { "the dialog never answered" }
            Thread.sleep(10)
            settle()
        }
        return answer.getCompleted()
    }

    @Test
    fun theControlsInsideAreTheAnswer() {
        val answer = ask(dialog(), ready(SwitchBlock("loud", "大声", value = true), InputBlock("name", "text", title = "名字"), ButtonsBlock("b", "button", listOf(ModPageButton("试一下", action = ModPageAction(run = 3L))))))
        rule.onNodeWithText("先选一下").assertIsDisplayed()
        rule.onNodeWithText("试一下").performClick()
        rule.onNodeWithText("大声").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("晚安")
        settle()
        runBlocking { verify(fake.view).press(3L, null) }
        verify(fake.view).edit("loud", JsonPrimitive(false))
        verify(fake.view).edit("name", JsonPrimitive("晚安"))
        assertFalse(answer.isCompleted)
        ok.assertIsEnabled().performClick()
        // 页面是假的，改了什么由它自己记
        assertEquals("""{"loud":true,"name":""}""", answered(answer).toString())
        verify(fake.view).close()
    }

    /** 播放页在弹窗下面打开，弹窗不收起来就挡在上面 */
    @Test
    fun aSongInsideClosesTheDialogBeforeItPlays() {
        // 歌曲行要看歌在不在收藏里，数据库只肯在主进程里打开
        val application = ApplicationProvider.getApplicationContext<Application>()
        application.applicationInfo.processName = Application.getProcessName()
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
        LocalMediaHostAccess.bind(AndroidLocalMediaDownloads, AndroidLocalMediaCovers, CrashLogCleanup(ExceptionHandler::clearCrashLogs))
        val played = mutableListOf<Pair<String, Boolean>>()
        val player = PageSongPlayer(play = { songs, index, _ -> played += songs[index].name to (screen.ask.value == null) }, playNow = {}, playNext = {}, playLast = {})
        val song = SongItem(1L, "晚安曲", "Neri", "", 0L, 0L, null)
        val answer = ask(dialog(), ready(SongsBlock("songs", listOf(song))), player)
        rule.onNodeWithText("晚安曲").performClick()
        val given = answered(answer)
        assertTrue("$given", given == null || given == JsonNull)
        assertEquals(listOf("晚安曲" to true), played)
        rule.onAllNodesWithText("先选一下").assertCountEquals(0)
    }

    @Test
    fun aSheetKnowsWhichButtonWasUsed() {
        val buttons = listOf(ModDialogButton("保存", JsonPrimitive("save")), ModDialogButton("另存", JsonPrimitive("copy")))
        val answer = ask(dialog(ModDialogStyle.Sheet).copy(buttons = buttons), ready(SwitchBlock("loud", "大声", value = true), TextBlock("t#1", "说明文字")))
        rule.onNodeWithText("说明文字").assertIsDisplayed()
        rule.onNodeWithText("另存").performClick()
        assertEquals("""{"button":"copy","values":{"loud":true}}""", answered(answer).toString())
    }

    @Test
    fun aLongListScrollsAndLoadsMore() {
        val rows = List(200) { PageRow("$it", "第 $it 首", action = ModPageAction(run = 7L)) }
        ask(dialog(), ready(ListBlock("l", rows, ModPaging(5L))))
        ok.assertIsDisplayed()
        rule.onNodeWithText("第 199 首").assertDoesNotExist()
        runBlocking { verify(fake.view, never()).more("l") }
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(200)
        settle()
        rule.onNodeWithText("第 199 首").assertIsDisplayed()
        runBlocking { verify(fake.view).more("l") }
        ok.assertIsDisplayed()
    }

    @Test
    fun nothingCanBeConfirmedBeforeTheBlocksAreThere() {
        val answer = ask(dialog(), ModPageState(""))
        ok.assertIsNotEnabled()
        fake.state.value = ModPageState("", error = IOException("断网了"))
        settle()
        rule.onNodeWithText("断网了", substring = true).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.server_retry)).performClick()
        settle()
        runBlocking { verify(fake.view).load() }
        fake.state.value = ready(TextBlock("t#1", "来了"))
        settle()
        rule.onNodeWithText("来了").assertIsDisplayed()
        ok.assertIsEnabled().performClick()
        assertEquals("no control inside", JsonPrimitive(true), answered(answer))
    }

    @Test
    fun theScriptCanCloseItWithAnAnswerOfItsOwn() {
        val answer = ask(dialog(ModDialogStyle.Sheet), ready(TextBlock("t#1", "选一个")))
        round++
        settle()
        rule.onNodeWithText("选一个").assertIsDisplayed()
        verify(fake.view, never()).close()
        fake.state.value = fake.state.value.copy(finished = true, answer = JsonPrimitive("done"))
        assertEquals(JsonPrimitive("done"), answered(answer))
        verify(fake.view).close()
    }

    @Test
    fun closingWithoutAnAnswerIsNotTheUserSayingNo() {
        val answer = ask(dialog(), ready(TextBlock("t#1", "选一个")))
        fake.state.value = fake.state.value.copy(finished = true)
        assertEquals("the script closed it, so it may go on asking", JsonNull, answered(answer))
    }

    @Test
    fun anotherPageOpensAfterTheDialogIsGone() {
        val target = ModPageTarget("all")
        val answer = ask(dialog(), ready(TextBlock("t#1", "选一个")))
        screen.openPage("a.b", target)
        verify(fake.mods, never()).openPage("a.b", target)
        assertEquals(null, answered(answer))
        verify(fake.mods).openPage("a.b", target)
    }

    @Test
    fun aQuestionFromInsideComesOnTop() {
        val answer = ask(dialog(), ready(TextBlock("t#1", "选一个")))
        val sure = GlobalScope.async(start = CoroutineStart.UNDISPATCHED) { screen.ask(owner.name, ModDialog("真的吗", confirm = "真的", owner = owner)) }
        settle()
        rule.onNodeWithText("选一个").assertExists()
        rule.onNodeWithText("真的").performClick()
        assertEquals(JsonPrimitive(true), answered(sure))
        val wish = ModWish.Permission(ModPermission.Volume)
        val permission = GlobalScope.async(start = CoroutineStart.UNDISPATCHED) { screen.consent(ModConsent(fake.mod(), wish, "", false)) }
        settle()
        rule.onNodeWithText(text(CoreCommonR.string.mod_consent_refuse)).performClick()
        assertEquals(ModConsentAnswer.Deny, answered(permission))
        assertFalse(answer.isCompleted)
        answer.cancel()
    }

    /** 模组把弹窗做得再像权限询问，也去不掉“来自哪个模组”，也写不出应用自己的那一行 */
    @Test
    fun aModCannotDrawAPermissionQuestion() {
        val name = owner.name
        val fakeTitle = rule.activity.getString(CoreCommonR.string.mod_consent_title, name)
        val seal = text(CoreCommonR.string.mod_consent_by_app)
        val byline = rule.activity.getString(CoreCommonR.string.mod_dialog_from, name)
        val copied = dialog().copy(
            title = fakeTitle, message = "", icon = ModDialogIcon.Own, confirm = text(CoreCommonR.string.mod_consent_agree), cancel = text(CoreCommonR.string.mod_consent_refuse)
        )
        val answer = ask(copied, ready(ButtonsBlock("b", "button", List(30) { ModPageButton("钮 $it") }), TextBlock("t#1", seal)))
        for (scrolled in listOf(0, 1)) {
            rule.onNode(hasScrollToIndexAction()).performScrollToIndex(scrolled)
            settle()
            rule.onNodeWithText(byline).assertIsDisplayed()
            val list = rule.onNode(hasScrollToIndexAction()).getUnclippedBoundsInRoot()
            assertTrue("nothing the mod draws reaches the line", rule.onNodeWithText(byline).getUnclippedBoundsInRoot().bottom <= list.top)
        }
        rule.onNodeWithText(text(CoreCommonR.string.action_cancel)).assertDoesNotExist()
        answer.cancel()
        settle()
        val real = GlobalScope.async(start = CoroutineStart.UNDISPATCHED) { screen.consent(ModConsent(fake.mod(), ModWish.Permission(ModPermission.Volume), "", false)) }
        settle()
        rule.onNodeWithText(seal).assertIsDisplayed()
        assertTrue("the real one never says it is from a mod", rule.onAllNodesWithText(byline).fetchSemanticsNodes().isEmpty())
        real.cancel()
    }

    @Test
    fun theNameOfAModCannotPushTheSentenceAway() {
        assertEquals("小助手", modNameLine(" 小\u202E助\n手 ".replace("\n", "")))
        assertEquals("a b", modNameLine("a\nb"))
        assertEquals(40, modNameLine("名".repeat(256)).length)
        assertEquals("a family stays together", "👨‍👩‍👧", modNameLine("👨‍👩‍👧"))
    }

    @Test
    fun cardsCanBeSeenOnEveryGround() {
        for (colors in listOf(lightColorScheme(surfaceContainerHigh = Color.White, surfaceContainerLow = Color.White), darkColorScheme())) {
            val box = askColors(colors, ModDialogStyle.Box)
            assertEquals(colors.surfaceContainerHigh, box.background)
            assertNotEquals(box.background, box.surfaceContainerLow)
            assertEquals(box.surfaceContainerLow, box.surfaceContainer)
            assertEquals(colors.surface, askColors(colors, ModDialogStyle.Sheet).background)
        }
    }

    @Test
    fun whatIsShownInsteadOfTheBlocks() {
        val failed = ModPageState("", error = IOException("x"))
        assertEquals(
            listOf(ModAskPhase.Gone, ModAskPhase.Waiting, ModAskPhase.Failed, ModAskPhase.Ready),
            listOf(ModAskPhase.of(false, ready()), ModAskPhase.of(true, ModPageState("")), ModAskPhase.of(true, failed), ModAskPhase.of(true, failed.copy(ready = true)))
        )
    }
}
