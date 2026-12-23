package moe.ouom.neriplayer.ui.screen.mod.account

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.activity.auth.mod.ModWebLoginActivity
import moe.ouom.neriplayer.activity.auth.mod.ModWebLoginAnswer
import moe.ouom.neriplayer.activity.auth.mod.ModWebLoginContract
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.account.ModAccounts
import moe.ouom.neriplayer.mod.account.ModQrCode
import moe.ouom.neriplayer.mod.account.ModQrState
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModLoginField
import moe.ouom.neriplayer.mod.manifest.ModLoginSpec
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.manifest.ModWebLogin
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.mod.ModLoginViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModLoginDialogTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val accounts = mock(ModAccounts::class.java)
    private val code = mock(ModQrCode::class.java)
    private var open by mutableStateOf(true)
    private val form = listOf(ModLoginField("user", "账号"))
    private val webOnly = ModLoginSpec(form = false, web = ModWebLogin("https://example.com/login", listOf("token")))
    private val cookies = mapOf("token" to "1")

    private fun mod(login: ModLoginSpec, vararg hosts: String = arrayOf("example.com")) = InstalledMod(
        ModManifest("a.b", ModKind.Neri, "我的模组", permissions = listOf("network"), networkHosts = hosts.toList()), "", enabled = true,
        grants = setOf("network"), contributions = ModContributions(source = ModSourceSpec("测试音源", login = login))
    )

    private fun show(mod: InstalledMod): ModLoginViewModel {
        val vm = ModLoginViewModel(accounts)
        rule.setContent { MaterialTheme { if (open) ModLoginDialog(mod, vm) { open = false } } }
        return vm
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()

    private fun pass(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    @Test
    fun aFormReportsWhatWentWrongAndClosesWhenItWorks() {
        doAnswer { throw IOException("wrong password") }.doAnswer { "me" }.`when`(accounts)
            .let { runBlocking { it.login("a.b", mapOf("user" to "me"), emptyList()) } }
        show(mod(ModLoginSpec(fields = form)))
        rule.onNode(hasSetTextAction()).performTextInput("me")
        rule.onNodeWithText("你填写的内容会直接交给模组「我的模组」，请确认你信任它的作者").assertIsDisplayed()
        tap("登录")
        rule.onNodeWithText("wrong password", substring = true).assertExists()
        assertTrue(open)
        tap("登录")
        rule.waitForIdle()
        assertFalse(open)
    }

    @Test
    fun theWindowOfOneModKeepsOutOfAnother() {
        val vm = show(mod(ModLoginSpec(fields = form)))
        val failure = UiText.Resource(CoreCommonR.string.mod_login_bad_server)
        val message = rule.activity.getString(failure.id)
        vm.fail("other", failure)
        rule.waitForIdle()
        rule.onNodeWithText(message).assertDoesNotExist()
        vm.finishWeb("other", ModWebLoginAnswer(emptyMap(), "", ""))
        rule.waitForIdle()
        assertTrue("only its own sign-in closes it", open)
        vm.fail("a.b", failure)
        rule.onNodeWithText(message).assertExists()
        vm.finishWeb("a.b", ModWebLoginAnswer(emptyMap(), "", ""))
        rule.waitForIdle()
        assertFalse(open)
    }

    @Test
    fun aCodeIsReplacedOnceItExpired() {
        `when`(code.text).thenReturn("https://example.com/scan")
        `when`(code.hint).thenReturn("用测试应用扫码")
        val states = ArrayDeque(listOf(ModQrState.Waiting, ModQrState.Scanned, ModQrState.Expired, ModQrState.Done))
        runBlocking {
            `when`(accounts.startQr("a.b")).thenReturn(code)
            `when`(accounts.checkQr("a.b", code)).thenAnswer { states.removeFirst() }
        }
        show(mod(ModLoginSpec(form = false, qr = true)))
        rule.onNodeWithContentDescription("扫码").assertExists()
        rule.onNodeWithText("用测试应用扫码").assertExists()
        rule.onNodeWithText("换一张").assertDoesNotExist()
        pass(4_100)
        rule.onNodeWithText("已扫码，请在手机上确认").assertExists()
        pass(2_000)
        rule.onNodeWithText("二维码已过期").assertExists()
        tap("换一张")
        pass(2_100)
        rule.waitForIdle()
        assertFalse(open)
    }

    @Test
    fun aWebPageOpensInItsOwnActivity() {
        show(mod(ModLoginSpec(fields = form, web = ModWebLogin("https://example.com/login", listOf("token")))))
        rule.onNodeWithText("在打开的网页上登录，完成后会自动回到这里").assertExists()
        tap("打开登录页")
        val intent = shadowOf(rule.activity).nextStartedActivityForResult.intent
        assertEquals(ModWebLoginActivity::class.java.name, intent.component?.className)
        tap("填写")
        rule.onNode(hasSetTextAction()).assertExists()
    }

    private fun openPage(): Intent {
        tap("打开登录页")
        return shadowOf(rule.activity).nextStartedActivityForResult.intent
    }

    /** 网页登录好了，结果带着打开它时的那个编号回来 */
    private fun answer(page: Intent) = rule.runOnUiThread {
        val answer = ModWebLoginAnswer(cookies, "", "", ModWebLoginContract.page(page)!!.attempt)
        shadowOf(rule.activity).receiveResult(page, Activity.RESULT_OK, ModWebLoginContract.result(answer))
    }

    private fun signIns() = mockingDetails(accounts).invocations.count { it.method.name.startsWith("finishWeb") }

    @Test
    fun aWebSignInSurvivesARestartOfTheApp() {
        val vm = ModLoginViewModel(accounts)
        val tester = StateRestorationTester(rule)
        tester.setContent { MaterialTheme { if (open) ModLoginDialog(mod(webOnly), vm) { open = false } } }
        val page = openPage()
        tester.emulateSavedInstanceStateRestore()
        answer(page)
        rule.waitForIdle()
        assertEquals(1, signIns())
        assertFalse(open)
    }

    @Test
    fun aWebSignInThatComesTooLateIsDropped() {
        var shown by mutableStateOf(mod(webOnly).copy(accountName = "me", accountExpired = true))
        val vm = ModLoginViewModel(accounts)
        rule.setContent { MaterialTheme { ModLoginDialog(shown, vm) { open = false } } }
        val old = openPage()
        shown = shown.copy(accountName = null, accountExpired = false)
        rule.waitForIdle()
        answer(old)
        rule.waitForIdle()
        assertEquals("the user signed out meanwhile", 0, signIns())
        assertTrue(open)
        answer(openPage())
        rule.waitForIdle()
        assertEquals(1, signIns())
        assertFalse(open)
    }

    @Test
    fun fieldsLeftEmptyAreSentAsWell() {
        show(mod(ModLoginSpec(fields = form + ModLoginField("note", "备注"))))
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("me")
        tap("登录")
        rule.waitForIdle()
        runBlocking { verify(accounts).login("a.b", mapOf("user" to "me", "note" to ""), emptyList()) }
    }

    @Test
    fun aPageTheModDidNotDeclareStaysClosed() {
        show(mod(ModLoginSpec(form = false, web = ModWebLogin("https://example.com/login")), "example.org"))
        rule.onNodeWithText("在打开的网页上登录，完成后点右上角的「完成」").assertExists()
        tap("打开登录页")
        rule.onNodeWithText("模组没有声明要访问这个登录页，或者你没有允许它联网").assertExists()
        assertEquals(null, shadowOf(rule.activity).nextStartedActivityForResult)
    }

    @Test
    fun anExpiredAccountCanStillSignOut() {
        val mod = mod(ModLoginSpec(fields = form)).copy(accountName = "me", accountExpired = true)
        show(mod)
        rule.onNodeWithText("取消").assertExists()
        rule.onNodeWithText("登录").assertExists()
        tap("退出登录")
        rule.waitForIdle()
        assertFalse(open)
        runBlocking { verify(accounts).logout("a.b") }
    }

    @Test
    fun aCodeReadsBackAsItsText() {
        val text = "https://example.com/扫码?token=1234567890"
        val bitmap = qrBitmap(text)
        val scale = 4
        val side = bitmap.width * scale
        val pixels = IntArray(side * side) { bitmap.getPixel(it % side / scale, it / side / scale) }
        val picture = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        assertEquals(text, QRCodeReader().decode(picture).text)
    }
}
