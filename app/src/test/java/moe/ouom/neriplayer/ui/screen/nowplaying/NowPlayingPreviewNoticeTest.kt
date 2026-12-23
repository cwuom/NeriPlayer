package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.onboarding.StartupPreviewPlaybackSource
import moe.ouom.neriplayer.ui.onboarding.buildStartupPreviewLyrics
import moe.ouom.neriplayer.ui.onboarding.startupPreviewTestSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NowPlayingPreviewNoticeTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val host = SnackbarHostState()
    private var notice: ((Int) -> Unit)? = null
    private var bottomPadding = Dp.Unspecified

    private fun render(source: NowPlayingPlaybackSource) {
        rule.setContent {
            CompositionLocalProvider(LocalNowPlayingPlaybackSource provides source) {
                notice = rememberPreviewNotice(host)
                bottomPadding = previewNoticeBottomPadding()
            }
        }
        rule.waitForIdle()
    }

    private fun renderPreview() =
        render(StartupPreviewPlaybackSource(startupPreviewTestSong(), buildStartupPreviewLyrics(listOf("a"))))

    private fun tap(title: Int) = rule.runOnIdle { checkNotNull(notice)(title) }

    private fun shownMessage() = rule.runOnIdle { host.currentSnackbarData?.visuals?.message }

    private fun messageFor(title: Int) =
        context.getString(AppR.string.onboarding_preview_button_notice, context.getString(title))

    @Test
    fun theRealPlayerHasNoNotice() {
        render(PlayerManagerNowPlayingPlaybackSource)
        assertNull(notice)
        assertEquals(0.dp, bottomPadding)
    }

    @Test
    fun aTapNamesTheButton() {
        renderPreview()
        tap(CoreCommonR.string.playlist_queue)
        assertEquals(messageFor(CoreCommonR.string.playlist_queue), shownMessage())
    }

    @Test
    fun anotherButtonReplacesTheNoticeAtOnce() {
        renderPreview()
        tap(CoreCommonR.string.playlist_queue)
        tap(CoreCommonR.string.cd_audio_device)
        tap(CoreCommonR.string.playlist_add_to)
        assertEquals(messageFor(CoreCommonR.string.playlist_add_to), shownMessage())
        rule.runOnIdle { host.currentSnackbarData?.dismiss() }
        // 前两条已经取消，不会在最后一条之后再冒出来
        assertNull(shownMessage())
    }

    @Test
    fun tappingTheSameButtonAgainKeepsTheNotice() {
        renderPreview()
        tap(CoreCommonR.string.karaoke_title)
        val first = rule.runOnIdle { host.currentSnackbarData }
        assertNotNull(first)
        tap(CoreCommonR.string.karaoke_title)
        assertSame(first, rule.runOnIdle { host.currentSnackbarData })
    }
}
