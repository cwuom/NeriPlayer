package moe.ouom.neriplayer.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.core.download.quality.DownloadQualityPlatform
import moe.ouom.neriplayer.core.download.quality.DownloadQualityRequest
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.settings.home.InternationalHomeLayout
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 揭示快照需要 Robolectric 提供的 Bitmap，纯 JVM 下 Android 桩会返回 null
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NeriAppStateHoldersTest {
    @Test
    fun `theme reveal is active only with both origin and fallback color`() {
        val reveal = AppThemeRevealState()
        reveal.originWindow = Offset(10f, 20f)
        assertFalse(reveal.active)
        reveal.fallbackColorArgb = 0xFF000000.toInt()
        assertTrue(reveal.active)
    }

    @Test
    fun `finishing a stale reveal keeps the current reveal visible`() {
        val reveal = AppThemeRevealState()
        reveal.captureToken = 3
        reveal.originWindow = Offset.Zero
        reveal.fallbackColorArgb = 1
        reveal.startRadiusPx = 12f

        reveal.finish(captureToken = 2)
        assertTrue(reveal.active)

        reveal.finish(captureToken = 3)
        assertFalse(reveal.active)
        assertEquals(0f, reveal.startRadiusPx)
    }

    @Test
    fun `clearing the reveal invalidates pending capture and pending theme flags`() {
        val reveal = AppThemeRevealState()
        val captureJob = Job()
        reveal.captureJob = captureJob
        reveal.captureInFlight = true
        reveal.modeWriteInFlight = true
        reveal.pendingFollowSystemDark = true
        reveal.pendingForceDark = false
        reveal.originWindow = Offset.Zero
        reveal.fallbackColorArgb = 1

        reveal.clear()

        assertEquals(1, reveal.captureToken)
        assertTrue(captureJob.isCancelled)
        assertNull(reveal.captureJob)
        assertFalse(reveal.captureInFlight)
        assertFalse(reveal.modeWriteInFlight)
        assertNull(reveal.pendingFollowSystemDark)
        assertNull(reveal.pendingForceDark)
        assertFalse(reveal.active)
    }

    @Test
    fun `usb background prompt stays pending until settings and the session check finish`() {
        val prompt = UsbBackgroundPermissionPromptState(mutableStateOf(false))
        val usbEnabled = mutableStateOf<Boolean?>(null)
        val suppressed = mutableStateOf<Boolean?>(null)
        val prefs = preferences(storedUsbExclusivePlayback = usbEnabled, promptSuppressed = suppressed)

        assertTrue(prompt.isCheckPending(prefs, lifecycleResumed = true))

        usbEnabled.value = true
        suppressed.value = false
        assertTrue(prompt.isCheckPending(prefs, lifecycleResumed = true))
        assertFalse(prompt.isCheckPending(prefs, lifecycleResumed = false))

        prompt.handledInSession = true
        assertFalse(prompt.isCheckPending(prefs, lifecycleResumed = true))

        prompt.handledInSession = false
        suppressed.value = true
        assertFalse(prompt.isCheckPending(prefs, lifecycleResumed = true))
    }

    @Test
    fun `pending theme flags win until the stored preference catches up`() {
        val reveal = AppThemeRevealState()
        assertTrue(reveal.resolveFollowSystemDark(stored = true))
        assertFalse(reveal.resolveForceDark(stored = false))
        reveal.pendingFollowSystemDark = false
        reveal.pendingForceDark = true
        assertFalse(reveal.resolveFollowSystemDark(stored = true))
        assertTrue(reveal.resolveForceDark(stored = false))
    }

    @Test
    fun `theme colors animate only while no reveal snapshot covers the screen`() {
        val reveal = AppThemeRevealState()
        assertTrue(reveal.animatesThemeColors)
        reveal.snapshot = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()
        assertFalse(reveal.animatesThemeColors)
    }

    @Test
    fun `background alpha preview overrides the stored value`() {
        assertEquals(0.3f, resolveEffectiveBackgroundImageAlpha(pendingAlpha = null, storedAlpha = 0.3f))
        assertEquals(0.7f, resolveEffectiveBackgroundImageAlpha(pendingAlpha = 0.7f, storedAlpha = 0.3f))
    }

    @Test
    fun `global dialogs wait for the usb prompt and pending traffic confirmations`() {
        val prompt = UsbBackgroundPermissionPromptState(mutableStateOf(false))
        val prefs = preferences(
            storedUsbExclusivePlayback = mutableStateOf(false),
            promptSuppressed = mutableStateOf(false)
        )
        assertFalse(prompt.blocksGlobalDialogs(prefs, lifecycleResumed = true, trafficRiskRequest = null, downloadQualityRequest = null))

        prompt.dialogVisible = true
        assertTrue(prompt.blocksGlobalDialogs(prefs, lifecycleResumed = true, trafficRiskRequest = null, downloadQualityRequest = null))

        prompt.dialogVisible = false
        val unknownPrefs = preferences()
        assertTrue(prompt.blocksGlobalDialogs(unknownPrefs, lifecycleResumed = true, trafficRiskRequest = null, downloadQualityRequest = null))
    }

    @Test
    fun `choosing a download quality opens the global dialogs and waits for the traffic prompt`() {
        val prompt = UsbBackgroundPermissionPromptState(mutableStateOf(false))
        val prefs = preferences(storedUsbExclusivePlayback = mutableStateOf(false), promptSuppressed = mutableStateOf(false))
        val quality = DownloadQualityRequest(
            1L, emptyList(), false, listOf(DownloadQualityPlatform.Netease), emptyList(), DownloadAudioQualitySelection("exhigh", "high", "high")
        )
        assertTrue(prompt.blocksGlobalDialogs(prefs, lifecycleResumed = true, trafficRiskRequest = null, downloadQualityRequest = quality))

        val dialogs = AppGlobalDialogs(null, {}, quality, prompt, canShow = true)
        assertEquals(quality, dialogs.shownDownloadQualityRequest)
        assertNull(dialogs.copy(canShow = false).shownDownloadQualityRequest)
        val traffic = TrafficRiskDownloadRequest(1L, emptyList(), TrafficNetworkType.MOBILE, isBatch = false)
        assertNull(dialogs.copy(trafficRiskRequest = traffic).shownDownloadQualityRequest)
    }

    @Test
    fun `derived preferences fall back to startup values until settings arrive`() {
        val storedUsb = mutableStateOf<Boolean?>(null)
        val internationalization = mutableStateOf<Boolean?>(null)
        val backgroundImage = mutableStateOf<String?>(null)
        val prefs = preferences(
            startupPlayback = PlaybackPreferenceSnapshot(usbExclusivePlayback = true),
            storedUsbExclusivePlayback = storedUsb,
            internationalizationEnabled = internationalization,
            backgroundImageUri = backgroundImage
        )

        assertTrue(prefs.usbExclusivePlayback)
        storedUsb.value = false
        assertFalse(prefs.usbExclusivePlayback)

        assertFalse(prefs.showHomeBilibiliCard)
        internationalization.value = false
        assertTrue(prefs.showHomeBilibiliCard)

        assertFalse(prefs.hasCustomBackground)
        backgroundImage.value = "content://background"
        assertTrue(prefs.hasCustomBackground)
    }

    private fun preferences(
        startupPlayback: PlaybackPreferenceSnapshot = PlaybackPreferenceSnapshot(),
        storedUsbExclusivePlayback: MutableState<Boolean?> = mutableStateOf(null),
        promptSuppressed: MutableState<Boolean?> = mutableStateOf(null),
        internationalizationEnabled: MutableState<Boolean?> = mutableStateOf(null),
        backgroundImageUri: MutableState<String?> = mutableStateOf(null)
    ): NeriAppPreferences = NeriAppPreferences(
        startupPlaybackPreferences = startupPlayback,
        storedFollowSystemDark = mutableStateOf(true),
        dynamicColorEnabled = mutableStateOf(true),
        storedForceDark = mutableStateOf(false),
        devModeEnabled = mutableStateOf(false),
        alwaysRecordLogsEnabled = mutableStateOf(false),
        themeSeedColor = mutableStateOf("#000000"),
        themePaletteStyleValue = mutableStateOf("TonalSpot"),
        themeColorSpecValue = mutableStateOf("SPEC_2021"),
        lyricBlurEnabled = mutableStateOf(true),
        lyricBlurAmount = mutableStateOf(1.5f),
        advancedLyricsEnabled = mutableStateOf(true),
        coherentFeedbackEnabled = mutableStateOf(false),
        advancedBlurEnabled = mutableStateOf(true),
        enhancedAdvancedBlurEnabled = mutableStateOf(false),
        enhancedAdvancedBlurRadiusDp = mutableStateOf(0f),
        advancedBlurQuality = mutableStateOf(AdvancedBlurQuality.Default),
        advancedBlurQualityChosen = mutableStateOf(null),
        nowPlayingAudioReactiveEnabled = mutableStateOf(true),
        nowPlayingDynamicBackgroundEnabled = mutableStateOf(true),
        nowPlayingCoverBlurBackgroundEnabled = mutableStateOf(false),
        nowPlayingCoverBlurAmount = mutableStateOf(1.5f),
        nowPlayingCoverBlurDarken = mutableStateOf(0.2f),
        lyricFontScales = mutableStateOf(LyricFontScales(1f, 1f, 1f, 1f)),
        lyricLineSpacingScale = mutableStateOf(1f),
        backgroundImageUri = backgroundImageUri,
        backgroundImageBlur = mutableStateOf(0f),
        backgroundImageAlpha = mutableStateOf(0.3f),
        hapticFeedbackEnabled = mutableStateOf(true),
        showCoverSourceBadge = mutableStateOf(true),
        showSongSubtitles = mutableStateOf(true),
        nowPlayingKeepScreenOn = mutableStateOf(true),
        showLyricTranslation = mutableStateOf(true),
        defaultStartDestination = mutableStateOf(null),
        showHomeContinueCard = mutableStateOf(true),
        showHomeTrendingCard = mutableStateOf(true),
        showHomeRadarCard = mutableStateOf(true),
        showHomeRecommendedCard = mutableStateOf(true),
        homePodcastCardEnabled = mutableStateOf(true),
        homeBilibiliCardEnabled = mutableStateOf(true),
        internationalizationEnabled = internationalizationEnabled,
        internationalHomeLayout = mutableStateOf<InternationalHomeLayout?>(null),
        storedUsbExclusivePlayback = storedUsbExclusivePlayback,
        usbExclusiveBackgroundPermissionPromptSuppressed = promptSuppressed,
        allowMixedPlayback = mutableStateOf(false),
        preemptAudioFocus = mutableStateOf(true),
        miniPlayerAutoHideOnScroll = mutableStateOf(false)
    )
}
