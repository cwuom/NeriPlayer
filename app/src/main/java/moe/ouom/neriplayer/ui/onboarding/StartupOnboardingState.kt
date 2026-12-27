package moe.ouom.neriplayer.ui.onboarding

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.PreviewThemePromptRepository
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository

private const val STARTUP_FINISH_CELEBRATION_LEAD_MILLIS = 520L

/** 界面语言；换语言会重建界面，选择要能留下来 */
@Stable
internal class StartupLanguageChoice(
    private val context: Context,
    private val code: MutableState<String>,
    private val onChanged: State<(LanguageManager.Language) -> Unit>
) {
    val selected: LanguageManager.Language
        get() = LanguageManager.Language.entries.firstOrNull { it.code == code.value } ?: LanguageManager.Language.SYSTEM

    fun select(language: LanguageManager.Language) {
        if (selected == language) return
        code.value = language.code
        LanguageManager.setLanguage(context, language)
        onChanged.value(language)
    }
}

/** 引导页各部分的状态，以及翻页时要先做的事 */
@Stable
internal class StartupOnboardingState(
    val repo: SettingsRepository,
    private val scope: CoroutineScope,
    val language: StartupLanguageChoice,
    val navigator: StartupNavigator,
    val consent: StartupConsent,
    val appearance: StartupAppearance,
    val motion: StartupMotionState,
    val personalization: StartupPersonalization,
    val permissions: StartupPermissions,
    val playback: StartupPlaybackChoices,
    previewState: State<StartupPlayerPreview>,
    sessionState: State<StartupOnboardingSession?>,
    private val nothingConnected: State<Boolean>,
    private val answerPreviewThemePrompt: suspend (enable: Boolean) -> Unit
) {
    val preview: StartupPlayerPreview by previewState

    /** 账号和同步，同意隐私说明之后才有 */
    val session: StartupOnboardingSession? by sessionState

    /** 一个平台都没连就要离开时，先确认一次；值是确认后要去的那一步 */
    var leavingUnconnectedTo by mutableStateOf<StartupStep?>(null)
        private set

    /** 平板横屏的播放页没有单独的歌词页 */
    val tabletLandscape: Boolean get() = StartupStep.Lyrics !in navigator.steps

    val skipTarget: StartupStep? get() = startupSkipTarget(navigator.current, permissions.needsNotification)

    fun goTo(step: StartupStep) {
        consent.closePolicy()
        navigator.goTo(step)
    }

    fun back() {
        consent.closePolicy()
        navigator.back()
    }

    fun next(origin: Offset? = null) = leaveFor(navigator.following, origin)

    fun skip() {
        skipTarget?.let { leaveFor(it, origin = null) }
    }

    private fun leaveFor(target: StartupStep, origin: Offset?) {
        if (!navigator.acceptsTaps || !permissions.allowNavigation) return
        when (navigator.current) {
            StartupStep.Style -> answerThemePrompt()
            StartupStep.Motion -> motion.confirm()
            StartupStep.Privacy -> if (!consent.accepted) return consent.agree()
            StartupStep.Permissions -> if (permissions.warnBeforeLeaving()) return
            StartupStep.Platforms -> if (nothingConnected.value && !playback.localOnly) {
                leavingUnconnectedTo = target
                return
            }
            StartupStep.LearningGuide -> return finish(origin)
            else -> Unit
        }
        goTo(target)
    }

    fun leaveUnconnected(proceed: Boolean) {
        val target = leavingUnconnectedTo ?: return
        leavingUnconnectedTo = null
        if (proceed) goTo(target)
    }

    fun openPlayerPreview() = preview.expand(lyrics = navigator.current == StartupStep.Lyrics)

    /** 同意要等宿主写入，写好时还停在隐私这一步才往下走 */
    internal fun onConsentWritten() {
        if (consent.takeAnswer() && shouldAdvanceAfterStartupConsent(navigator.current)) goTo(navigator.following)
    }

    private fun answerThemePrompt() {
        val clean = appearance.uiStyle == UiStyle.Clean
        scope.launch { runCatching { answerPreviewThemePrompt(clean) } }
    }

    private fun finish(origin: Offset?) {
        navigator.celebrate(origin)
        answerThemePrompt()
        scope.launch {
            delay(STARTUP_FINISH_CELEBRATION_LEAD_MILLIS.milliseconds)
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    personalization.saveScale()
                    if (Locale.getDefault().language != Locale.CHINESE.language) repo.hideLyricTranslationUnlessChosen()
                    repo.setStartupOnboardingCompleted(true)
                }.logFailure("StartupOnboarding") { "Save onboarding completion failed" }
            }
            if (saved.isFailure) navigator.stopCelebrating()
        }
    }
}

@Composable
internal fun rememberStartupOnboardingState(
    disclaimerAccepted: Boolean,
    initialUiStyle: UiStyle,
    reveal: StartupRevealController,
    onAcceptDisclaimer: () -> Unit,
    onLanguageChanged: (LanguageManager.Language) -> Unit
): StartupOnboardingState {
    val context = LocalContext.current
    val repo = AppContainer.settingsRepo
    val scope = rememberCoroutineScope()
    val navigator = rememberStartupNavigator(disclaimerAccepted)
    val consent = rememberStartupConsent(
        accepted = disclaimerAccepted,
        onAccept = onAcceptDisclaimer,
        reading = navigator.current == StartupStep.Privacy
    )
    val languageCode = rememberSaveable { mutableStateOf(LanguageManager.getCurrentLanguage(context).code) }
    val languageChanges by LanguageManager.changes.collectAsStateWithLifecycle()
    LaunchedEffect(languageChanges) { languageCode.value = LanguageManager.getCurrentLanguage(context).code }
    val languageChanged = rememberUpdatedState(onLanguageChanged)
    val appearance = StartupAppearance.remember(initialUiStyle, reveal)
    val autoSettings = remember(context) { AutoSettingsRepository(context.applicationContext) }
    val motion = rememberStartupMotionState(repo, autoSettings)
    val personalization = StartupPersonalization.remember(repo)
    val permissions = StartupPermissions.remember()
    val playback = StartupPlaybackChoices.remember(repo)
    val preview = rememberUpdatedState(rememberStartupPlayerPreview())
    val session = rememberUpdatedState(if (disclaimerAccepted) rememberStartupOnboardingSession() else null)
    val nothingConnected = rememberUpdatedState(session.value?.let { rememberStartupNoPlatformConnected(it) } ?: false)
    val state = remember(context, repo, appearance, motion, personalization, permissions, playback) {
        StartupOnboardingState(
            repo = repo,
            scope = scope,
            language = StartupLanguageChoice(context, languageCode, languageChanged),
            navigator = navigator,
            consent = consent,
            appearance = appearance,
            motion = motion,
            personalization = personalization,
            permissions = permissions,
            playback = playback,
            previewState = preview,
            sessionState = session,
            nothingConnected = nothingConnected,
            answerPreviewThemePrompt = { PreviewThemePromptRepository(context).answer(enable = it) }
        )
    }
    LaunchedEffect(state, disclaimerAccepted) { state.onConsentWritten() }
    val previewing = navigator.current.showsPlayerPreview
    LaunchedEffect(state, previewing) { if (!previewing) state.preview.rest() }
    return state
}
