package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateExternalBuild
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures
import moe.ouom.neriplayer.core.update.download.AppUpdateProgress
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

// 卡片在真实页面里位于可滚动列表中；测试里没有滚动容器，给足高度让展开按钮落在屏幕内
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h1600dp")
class AppUpdateSettingsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val calls = mutableListOf<String>()
    private val actions = AppUpdateStatusActions(
        onCheck = { calls += "check" },
        onUpdate = { calls += "update" },
        onCancel = { calls += "cancel" },
        onRetry = { calls += "retry" },
        onOpenReleasePage = { calls += "page:$it" },
        onUseProxy = { calls += "proxy" }
    )

    @Test
    fun `available update offers install, release page and its changelog`() {
        val candidate = AppUpdateTestFixtures.candidate().copy(
            pageUrl = "https://github.com/cwuom/NeriPlayer/releases/tag/x",
            notes = "### 📺 Casting (#688)\n- DLNA\n### 💓 Heartbeat\n- Shuffle"
        )
        setCard(AppUpdateState.Available(candidate))

        composeRule.onNodeWithText(text(R.string.app_update_status_available)).assertExists()
        composeRule.onNodeWithText("📺 Casting").assertExists()
        composeRule.onNodeWithText(text(R.string.app_update_action_update)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_action_release_page)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_notes_expand)).performClick()
        composeRule.onNodeWithText("DLNA").assertExists()

        assertEquals(listOf("update", "page:https://github.com/cwuom/NeriPlayer/releases/tag/x"), calls)
    }

    @Test
    fun `failed download can retry or check for a newer build`() {
        setCard(AppUpdateState.Failed(AppUpdateError.Network, AppUpdateTestFixtures.candidate().copy(pageUrl = "https://github.com/x")))

        composeRule.onNodeWithText(text(R.string.app_update_action_retry)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_action_check)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_action_release_page)).performClick()

        assertEquals(listOf("retry", "check", "page:https://github.com/x"), calls)
    }

    @Test
    fun `master CI build opens its run on GitHub`() {
        setCard(AppUpdateState.AvailableExternally(AppUpdateExternalBuild("bbbbbbbbb · #9", "b", null, "https://github.com/runs/9", 1)))

        composeRule.onNodeWithText(text(R.string.app_update_status_available_ci)).assertExists()
        composeRule.onNodeWithText(text(R.string.app_update_action_download_github)).performClick()

        assertEquals(listOf("page:https://github.com/runs/9"), calls)
    }

    @Test
    fun `download in progress can be cancelled`() {
        val progress = AppUpdateProgress(AppUpdateProgress.Stage.Download, 5, 10, usingDelta = true)
        setCard(AppUpdateState.Downloading(AppUpdateTestFixtures.candidate(), progress))

        composeRule.onNodeWithText(text(R.string.app_update_status_downloading_delta)).assertExists()
        composeRule.onNodeWithText(text(R.string.app_update_action_cancel)).performClick()

        assertEquals(listOf("cancel"), calls)
    }

    @Test
    fun `manual check is always available`() {
        setCard(AppUpdateState.Idle)

        composeRule.onNodeWithText(text(R.string.app_update_status_idle)).assertExists()
        composeRule.onNodeWithText(text(R.string.app_update_action_check)).assertIsEnabled().performClick()

        assertEquals(listOf("check"), calls)
    }

    @Test
    fun `switching to a preview channel needs confirmation`() {
        val changes = setChannelSetting(AppUpdateChannel.Release)

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_app_update_channel)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_channel_ci)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_channel_warning_title, text(R.string.app_update_channel_ci)))
            .assertExists()
        composeRule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        assertEquals(emptyList<AppUpdateChannel>(), changes)

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_app_update_channel)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_channel_nightly)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_channel_warning_confirm)).performClick()
        assertEquals(listOf(AppUpdateChannel.Nightly), changes)
    }

    @Test
    fun `switching back to release needs no warning`() {
        val changes = setChannelSetting(AppUpdateChannel.Ci)

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_app_update_channel)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_channel_release)).performClick()

        composeRule.onNodeWithText(text(R.string.app_update_channel_warning_confirm)).assertDoesNotExist()
        assertEquals(listOf(AppUpdateChannel.Release), changes)
    }

    @Test
    fun `a blocked check offers the proxy next to retry`() {
        setCard(AppUpdateState.Failed(AppUpdateError.Network), offersProxy = true)

        composeRule.onNodeWithText(text(R.string.app_update_error_network)).assertExists()
        composeRule.onNodeWithText(text(R.string.app_update_action_retry)).performClick()
        composeRule.onNodeWithText(text(R.string.app_update_action_use_proxy)).performClick()

        assertEquals(listOf("check", "proxy"), calls)
    }

    @Test
    fun `failures a proxy cannot solve do not mention it`() {
        setCard(AppUpdateState.Failed(AppUpdateError.Offline))

        composeRule.onNodeWithText(text(R.string.app_update_error_offline)).assertExists()
        composeRule.onNodeWithText(text(R.string.app_update_action_use_proxy)).assertDoesNotExist()
    }

    private fun setChannelSetting(channel: AppUpdateChannel): List<AppUpdateChannel> {
        val changes = mutableListOf<AppUpdateChannel>()
        composeRule.setContent {
            MaterialTheme {
                AppUpdateChannelSetting(
                    channel = channel,
                    onChannelChange = { changes += it }
                )
            }
        }
        return changes
    }

    private fun setCard(state: AppUpdateState, offersProxy: Boolean = false) {
        composeRule.setContent {
            MaterialTheme {
                AppUpdateStatusCard(
                    state = state,
                    channel = AppUpdateChannel.Release,
                    deltaEnabled = true,
                    actions = actions,
                    offersProxy = offersProxy
                )
            }
        }
    }

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
}
