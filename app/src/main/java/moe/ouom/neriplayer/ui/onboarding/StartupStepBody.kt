package moe.ouom.neriplayer.ui.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.region.rememberIsInternational
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 每一步可以操作的部分；[sceneActive] 为假时页面还在切换，先不联网也不播放动画 */
@Composable
internal fun StartupStepBody(step: StartupStep, state: StartupOnboardingState, sceneActive: Boolean) {
    when (step) {
        StartupStep.Language -> StartupLanguageStepBody(state.language.selected, state.language::select)
        StartupStep.Style -> StartupStyleStepBody(
            selectedStyle = state.appearance.uiStyle,
            themeInputs = state.appearance.inputs,
            onSelectStyle = state.appearance::requestStyle
        )
        StartupStep.Motion -> MotionBody(state)
        StartupStep.Privacy -> StartupPrivacyStepBody(
            accepted = state.consent.accepted,
            policyOpen = state.consent.policyOpen,
            onOpenPolicy = state.consent::openPolicy
        )
        StartupStep.Platforms -> PlatformsBody(state, sceneActive)
        StartupStep.Permissions -> PermissionsBody(state)
        StartupStep.PlaybackControls -> PlaybackControlsBody(state)
        StartupStep.Lyrics -> StartupLyricsContent(
            preferences = state.playback.layout,
            lyricFontScale = state.playback.fontScales.lyricsPageLyric,
            onLyricFontScaleChange = { state.playback.changeFontScale(LyricFontScaleTarget.LYRICS_PAGE_LYRIC, it) },
            onPreferencesChange = state.playback::changeLayout,
            onOpenPreview = state::openPlayerPreview
        )
        StartupStep.Ai -> StartupAiStepBody()
        StartupStep.Personalize -> PersonalizeBody(state)
        StartupStep.BackupRestore -> state.session?.let { StartupBackupRestoreStepBody(it) }
        StartupStep.LearningGuide -> StartupFinishStepBody(startupChoiceSummaries(state)) { state.goTo(it.step) }
    }
}

@Composable
private fun MotionBody(state: StartupOnboardingState) {
    val motion = state.motion
    StartupMotionStepBody(
        spec = motion.device,
        recommendation = motion.recommendation,
        selectedPreset = motion.preset,
        config = motion.shown,
        uiStyle = state.appearance.uiStyle,
        scanPlayed = motion.scanPlayed,
        onScanPlayed = { motion.scanPlayed = true },
        onSelectPreset = motion::choose,
        onConfigChange = motion::apply
    )
}

@Composable
private fun PlatformsBody(state: StartupOnboardingState, sceneActive: Boolean) {
    val international = rememberIsInternational()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        StartupRegionPicker(international, state.playback::changeRegion)
        StartupLocalOnlyOption(state.playback.localOnly, state.playback::changeLocalOnly)
        if (state.playback.localOnly) return@Column
        state.session?.let { StartupPlatformsStepBody(it, isActive = sceneActive, international = international) }
        // 换源只影响网易云歌曲，海外用户多半用不到，需要时在设置里开
        if (!international) StartupPlaybackSourceContent(
            autoSourceSwitchEnabled = state.playback.switchesSource,
            localSourceFallbackEnabled = state.playback.fallsBackToLocal,
            onSetFallbackEnabled = state.playback::changeSourceFallback
        )
    }
}

@Composable
private fun PermissionsBody(state: StartupOnboardingState) {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    val autoSettings = remember(context) { AutoSettingsRepository(context.applicationContext) }
    val checksForUpdates by autoSettings.updateCheckEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val permissions = state.permissions
    StartupPermissionContent(
        notificationPermissionSupported = permissions.notificationSupported,
        notificationPermissionGranted = permissions.notificationGranted,
        localMediaPermissionGranted = permissions.mediaGranted,
        onRequestNotificationPermission = permissions::requestNotification,
        onRequestLocalMediaPermission = permissions::requestMedia,
        updateCheck = StartupUpdateCheckOption(checksForUpdates) { enabled ->
            scope.launch { autoSettings.setUpdateCheckEnabled(enabled) }
        }
    )
}

/** 平板横屏时歌词大小并到播放界面这一步 */
@Composable
private fun PlaybackControlsBody(state: StartupOnboardingState) {
    val playback = state.playback
    if (state.tabletLandscape) {
        StartupNowPlayingLandscapeContent(
            preferences = playback.layout,
            lyricFontScale = playback.fontScales.lyricsPageLyric,
            onLyricFontScaleChange = { playback.changeFontScale(LyricFontScaleTarget.LYRICS_PAGE_LYRIC, it) },
            onPreferencesChange = playback::changeLayout,
            onOpenPreview = state::openPlayerPreview
        )
        return
    }
    StartupPlaybackControlsContent(
        preferences = playback.layout,
        coverLyricFontScale = playback.fontScales.coverLyric,
        onCoverLyricFontScaleChange = { playback.changeFontScale(LyricFontScaleTarget.COVER_LYRIC, it) },
        onPreferencesChange = playback::changeLayout,
        onOpenPreview = state::openPlayerPreview,
        immersiveMode = playback.immersive,
        onImmersiveModeChange = playback::changeImmersive
    )
}

@Composable
private fun PersonalizeBody(state: StartupOnboardingState) {
    val context = LocalContext.current
    val look = state.personalization
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(look::useBackground)
    }
    StartupPersonalizeStepBody(
        pendingUiScale = look.uiScale,
        onUiScaleChange = look::dragScale,
        onUiScaleCommit = look::commitScale,
        backgroundImageUri = look.backgroundUri,
        backgroundImageBlur = look.backgroundBlur,
        backgroundImageAlpha = look.backgroundAlpha,
        onSelectBackground = {
            picker.launchOrShowUnavailable(context, PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onClearBackground = look::clearBackground,
        onBackgroundBlurChange = look::dragBackgroundBlur,
        onBackgroundBlurCommit = look::commitBackgroundBlur,
        onBackgroundAlphaChange = look::dragBackgroundAlpha,
        onBackgroundAlphaCommit = look::commitBackgroundAlpha,
        isDarkTheme = state.appearance.isDark,
        onThemeToggleRequest = state.appearance::requestThemeToggle
    )
}

/** 前三步选过的语言、风格和动效 */
@Composable
internal fun startupChoiceSummaries(state: StartupOnboardingState): List<StartupChoiceSummary> {
    val preset = state.motion.preset
    return listOf(
        StartupChoiceSummary(StartupChoice.Language, Icons.Rounded.Translate, startupLanguageShortLabel(state.language.selected)),
        StartupChoiceSummary(StartupChoice.Style, Icons.Rounded.Palette, startupStyleLabel(state.appearance.uiStyle)),
        StartupChoiceSummary(StartupChoice.Motion, startupMotionPresetIcon(preset), startupMotionPresetLabel(preset))
    )
}

@Composable
private fun startupLanguageShortLabel(language: LanguageManager.Language): String =
    language.nativeName.ifEmpty { stringResource(AppR.string.onboarding_language_short_system) }
