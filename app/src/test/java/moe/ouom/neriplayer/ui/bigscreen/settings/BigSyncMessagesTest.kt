package moe.ouom.neriplayer.ui.bigscreen.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteSyncResult
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.message
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class BigSyncMessagesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val scope = MainScope()
    private val panels = BigPanelState()
    private val navigator = BigNavigator(mutableStateOf(BigSection.Settings))
    private var error by mutableStateOf<UiText?>(null)
    private var cleared = 0

    @After
    fun stop() = scope.cancel()

    /** 开着“清除配置”时同步失败了，关掉面板以后还是要说出来 */
    @Test
    fun anErrorBehindAPanelIsToldWhenThePanelCloses() {
        rule.setContent {
            val screen = BigEnvironment(rule.activity, scope, navigator, panels, mock(AppPlaybackActions::class.java)) {}
            CompositionLocalProvider(LocalBigScreen provides screen) {
                BigSyncMessages(null, error) {
                    cleared++
                    error = null
                }
            }
        }
        rule.runOnIdle { panels.show("Clear") {} }
        rule.runOnIdle { error = UiText.Literal("no network") }
        rule.runOnIdle { assertEquals(0, cleared) }
        rule.runOnIdle { panels.close() }
        rule.runOnIdle { assertEquals(1, cleared) }
    }

    @Test
    fun songsNeteaseRefusedAreCounted() {
        val resources = rule.activity.resources
        val text = NeteaseFavoriteSyncResult.Synced(skipped = 2, reason = "no copyright").message(resources)
        assertTrue(text, resources.getQuantityString(CoreCommonR.plurals.favorite_netease_sync_skipped, 2, 2) in text)
        assertTrue(text, "no copyright" in text)
        assertEquals(resources.getString(CoreCommonR.string.favorite_netease_sync_failed), NeteaseFavoriteSyncResult.Failed.message(resources))
    }
}
