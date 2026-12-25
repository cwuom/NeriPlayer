package moe.ouom.neriplayer.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutAction
import moe.ouom.neriplayer.data.model.navigation.LauncherShortcutRequest
import moe.ouom.neriplayer.navigation.Destinations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class PageShortcutTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var request by mutableStateOf<LauncherShortcutRequest?>(null)
    private lateinit var nowPlaying: AppNowPlayingState
    private var opened: String? = null

    @Test
    fun openingSettingsFromOutsideClosesThePlayerThatCoversThem() {
        rule.setContent {
            nowPlaying = rememberAppNowPlayingState(onNowPlayingOpenChanged = {})
            AppLauncherShortcutEffect(
                launcherShortcutRequest = request,
                playbackBootstrapReady = true,
                nowPlaying = nowPlaying,
                playback = AppPlaybackActions(nowPlaying) { _, _ -> },
                context = LocalContext.current,
                composeResources = LocalResources.current,
                navigateToMainTab = { opened = it },
                onRequestConsumed = { request = null }
            )
        }
        rule.runOnIdle { nowPlaying.show = true }
        rule.runOnIdle { request = LauncherShortcutRequest(1L, LauncherShortcutAction.OpenSettings) }
        rule.waitForIdle()

        assertEquals(Destinations.Settings.route, opened)
        assertFalse(nowPlaying.show)
        assertNull(request)
    }
}
