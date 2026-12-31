package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.settings.update.gitHubProxyPreferenceFlow
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentActions
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeAcceleratorActions
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeComputeSection
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeModelActions
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeProxyOffer
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.KaraokeSetupContent
import moe.ouom.neriplayer.ui.screen.nowplaying.karaoke.cannotReachGitHub
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 模型因为连不上 GitHub 而下载失败时，失败说明旁边的开启按钮 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h1600dp")
class GitHubProxyOfferTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val repository = SettingsRepository(application)
    private val calls = mutableListOf<String>()
    private var savedPreferences: Preferences? = null
    private var visible by mutableStateOf(true)

    @Before
    fun prepareSettings() {
        savedPreferences = runBlocking { application.dataStore.data.first() }
        turnProxy(on = false)
    }

    @After
    fun restoreSettings() {
        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        savedPreferences?.let { runBlocking { application.dataStore.updateData { _ -> it } } }
    }

    @Test
    fun `the proxy is turned on and the download retried only after agreeing`() {
        setContent {
            WordAlignmentActions(listOf(WordAlignmentAction.RETRY, WordAlignmentAction.USE_PROXY)) {
                calls += "$it, on=${isProxyOn()}"
            }
        }
        waitForButton()

        button().performClick()
        composeRule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        assertFalse(isProxyOn())
        assertEquals(emptyList<String>(), calls)

        button().performClick()
        composeRule.onNodeWithText(text(R.string.github_proxy_consent_confirm)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { calls.isNotEmpty() }

        // 下载开始时会读设置，必须先存好
        assertEquals(listOf("USE_PROXY, on=true"), calls)
        composeRule.waitUntil(TIMEOUT_MS) { !isButtonShown() }
    }

    @Test
    fun `karaoke offers the proxy only when GitHub could not be reached`() {
        var failure by mutableStateOf(KaraokeInstallFailure.NETWORK)
        setContent {
            KaraokeSetupContent(
                state = KaraokeUiState(install = KaraokeInstallState.Failed(failure)),
                actions = KaraokeModelActions({ calls += "download" }, {}, {}, {}, {}),
                onSelectCompute = {},
                onRetryAccelerator = {}
            )
        }
        waitForButton()

        composeRule.runOnIdle { failure = KaraokeInstallFailure.STORAGE }
        composeRule.waitForIdle()
        assertFalse(isButtonShown())

        composeRule.runOnIdle { failure = KaraokeInstallFailure.NETWORK }
        waitForButton()
        button().performClick()
        composeRule.onNodeWithText(text(R.string.github_proxy_consent_confirm)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { calls.isNotEmpty() }
        assertEquals(listOf("download"), calls)
    }

    @Test
    fun `an automatic retry in the background does not close the explanation`() {
        var install by mutableStateOf<KaraokeInstallState>(KaraokeInstallState.Failed(KaraokeInstallFailure.NETWORK))
        var actions by mutableStateOf(listOf(WordAlignmentAction.RETRY, WordAlignmentAction.USE_PROXY))
        setContent {
            KaraokeProxyOffer(install.cannotReachGitHub) { calls += "karaoke" }
            WordAlignmentActions(actions) { calls += "lyrics" }
        }
        listOf("karaoke", "lyrics").forEachIndexed { index, expected ->
            composeRule.waitUntil(TIMEOUT_MS) { buttons().fetchSemanticsNodes().size == 2 }
            buttons()[index].performClick()
            composeRule.runOnIdle {
                install = KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, 0L, 0L)
                actions = emptyList()
            }
            composeRule.waitForIdle()
            assertFalse(isButtonShown())

            composeRule.onNodeWithText(text(R.string.github_proxy_consent_confirm)).performClick()
            composeRule.waitUntil(TIMEOUT_MS) { calls.lastOrNull() == expected }
            turnProxy(on = false)
            composeRule.runOnIdle {
                install = KaraokeInstallState.Failed(KaraokeInstallFailure.NETWORK)
                actions = listOf(WordAlignmentAction.RETRY, WordAlignmentAction.USE_PROXY)
            }
        }
    }

    @Test
    fun `the button for the NPU version goes away after switching to the CPU`() {
        val npu = KaraokeAcceleratorState(
            offered = true, install = KaraokeInstallState.Failed(KaraokeInstallFailure.NETWORK)
        )
        var state by mutableStateOf(KaraokeUiState(install = KaraokeInstallState.Installed, computeChoices = KaraokeCompute.entries, accelerated = npu))
        setContent { KaraokeComputeSection(state, {}, KaraokeAcceleratorActions({ calls += "npu" }, {}, {})) }
        waitForButton()
        button().performClick()

        composeRule.runOnIdle { state = state.copy(settings = state.settings.copy(compute = KaraokeCompute.CPU)) }
        composeRule.waitForIdle()
        assertFalse(isButtonShown())

        // 正在看的说明还在，同意后只开启代理，不再下载用不上的文件
        composeRule.onNodeWithText(text(R.string.github_proxy_consent_confirm)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { isProxyOn() }
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `nothing is offered while the proxy is already on`() {
        turnProxy(on = true)
        setContent { WordAlignmentActions(listOf(WordAlignmentAction.RETRY, WordAlignmentAction.USE_PROXY)) {} }

        composeRule.onNodeWithText(text(CoreCommonR.string.karaoke_download_retry)).assertExists()
        composeRule.waitForIdle()
        assertFalse(isButtonShown())
    }

    private fun button() = composeRule.onNodeWithText(text(R.string.app_update_action_use_proxy))

    private fun buttons() = composeRule.onAllNodesWithText(text(R.string.app_update_action_use_proxy))

    private fun isButtonShown() = buttons().fetchSemanticsNodes().isNotEmpty()

    private fun waitForButton() = composeRule.waitUntil(TIMEOUT_MS) { isButtonShown() }

    private fun isProxyOn(): Boolean = runBlocking { repository.gitHubProxyPreferenceFlow.first() }.enabled

    private fun turnProxy(on: Boolean) =
        runBlocking { repository.setSetting(AutoSettingsSchema.appUpdate.gitHubProxyEnabled, on) }

    private fun setContent(content: @Composable () -> Unit) {
        composeRule.setContent { if (visible) MaterialTheme { content() } }
    }

    private fun text(id: Int): String = application.getString(id)

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
