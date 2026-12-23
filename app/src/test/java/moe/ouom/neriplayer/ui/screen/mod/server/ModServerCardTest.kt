package moe.ouom.neriplayer.ui.screen.mod.server

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.mod.manifest.ModServerSpec
import moe.ouom.neriplayer.mod.server.ModServerAddress
import moe.ouom.neriplayer.mod.server.ModServerProblem
import moe.ouom.neriplayer.mod.server.ModServerStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModServerCardTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val spec = ModServerSpec(8790, lan = true)
    private var status by mutableStateOf<ModServerStatus?>(null)
    private var address by mutableStateOf<ModServerAddress?>(null)
    private val done = mutableListOf<String>()

    private fun show(spec: ModServerSpec = this.spec) = rule.setContent {
        MaterialTheme {
            Column { ModServerContent(spec, status, address, { done += "retry" }, { done += it }, { done += "renew" }) }
        }
    }

    private fun shown(text: String) = rule.onNodeWithText(text, substring = true).assertIsDisplayed()
    private fun missing(text: String) = rule.onNodeWithText(text, substring = true).assertDoesNotExist()

    @Test
    fun theAddressIsShownWithoutTheKeyAndCopiedWithIt() {
        status = ModServerStatus(spec, lan = true)
        address = ModServerAddress("http://127.0.0.1:8790/?key=abc", "http://192.168.1.5:8790/?key=abc")
        show()
        shown("同一网络里的设备也能访问")
        shown("http://192.168.1.5:8790/")
        missing("abc")
        missing("不需要密钥")
        rule.onAllNodesWithText("复制").onLast().performClick()
        rule.onNodeWithText("更换密钥").performClick()
        assertEquals(listOf("http://192.168.1.5:8790/?key=abc", "renew"), done)
        rule.onNodeWithText("二维码").performClick()
        rule.onNodeWithContentDescription("二维码").assertExists()
        rule.onNodeWithText("收起").performClick()
        rule.onNodeWithContentDescription("二维码").assertDoesNotExist()
        address = ModServerAddress("http://127.0.0.1:8790/?key=abc", null)
        shown("现在没有连上 Wi-Fi 或热点")
    }

    @Test
    fun aPortKeptOnThisDeviceSaysWhichPermissionIsMissing() {
        status = ModServerStatus(spec, lan = false)
        show()
        shown("只有这台手机能访问")
        shown("让局域网访问端口")
        missing("在其他设备上打开")
    }

    @Test
    fun aPortWithoutAKeyIsNeverQuiet() {
        val open = ModServerSpec(8790, open = true)
        status = ModServerStatus(open, lan = false)
        address = ModServerAddress("http://127.0.0.1:8790/", null)
        show(open)
        shown("不需要密钥，能连上的人都可以用它")
        missing("更换密钥")
        missing("让局域网访问端口")
    }

    @Test
    fun aClosedPortSaysWhyAndOffersWhatHelps() {
        show()
        shown("没有开放")
        for ((problem, text) in mapOf(
            ModServerProblem.Invalid to "1024 到 65535", ModServerProblem.Reserved to "应用自己要用", ModServerProblem.Failed to "原因写在日志里",
            ModServerProblem.InUse to "被其他程序占着"
        )) {
            status = ModServerStatus(spec, lan = false, problem = problem)
            shown(text)
            missing("在这台手机上打开")
            rule.onAllNodesWithText("再试一次").assertCountEquals(if (problem == ModServerProblem.Failed || problem == ModServerProblem.InUse) 1 else 0)
        }
        rule.onNodeWithText("再试一次").performClick()
        assertEquals(listOf("retry"), done)
    }
}
