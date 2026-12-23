package moe.ouom.neriplayer.ui.onboarding

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.absoluteValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.UiDensityScalePreference
import moe.ouom.neriplayer.data.settings.appearance.UiDensityScaleRange
import moe.ouom.neriplayer.data.settings.background.BackgroundImageStorage
import moe.ouom.neriplayer.ui.effect.glass.isAdvancedGlassBackendSupported
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 设置里存的界面大小和背景图 */
private class StartupStoredLook(
    val uiScale: State<Float>,
    val backgroundUri: State<String?>,
    val backgroundBlur: State<Float>,
    val backgroundAlpha: State<Float>,
    val enhancedBlur: State<Boolean>
)

/** 界面大小和背景图；拖动时先只改预览，松手才写进设置 */
@Stable
internal class StartupPersonalization private constructor(
    private val context: Context,
    private val repo: SettingsRepository,
    private val scope: CoroutineScope,
    private val stored: StartupStoredLook,
    private val scaleRange: State<UiDensityScaleRange>,
    private val chosenScale: MutableFloatState,
    private val blurPrompt: MutableState<Boolean>
) {
    val uiScale: Float get() = scaleRange.value.normalize(chosenScale.floatValue)
    val backgroundUri: String? get() = stored.backgroundUri.value
    val hasBackground: Boolean get() = backgroundUri != null
    val backgroundBlur: Float get() = draggedBlur ?: stored.backgroundBlur.value
    val backgroundAlpha: Float get() = draggedAlpha ?: stored.backgroundAlpha.value
    private var draggedBlur by mutableStateOf<Float?>(null)
    private var draggedAlpha by mutableStateOf<Float?>(null)

    /** 刚选了背景图，问一次要不要开进阶高级模糊 */
    var enhancedBlurPromptVisible: Boolean by blurPrompt
        private set

    fun dragScale(scale: Float) {
        chosenScale.floatValue = scale
    }

    fun commitScale() {
        scope.launch { repo.setUiDensityScale(uiScale) }
    }

    /** 离开引导页时直接写入，不等还在排队的那一次 */
    suspend fun saveScale() = repo.setUiDensityScale(uiScale)

    fun dragBackgroundBlur(blur: Float) {
        draggedBlur = blur
    }

    fun commitBackgroundBlur(blur: Float) {
        scope.launch { repo.setBackgroundImageBlur(blur) }
    }

    fun dragBackgroundAlpha(alpha: Float) {
        draggedAlpha = alpha
    }

    fun commitBackgroundAlpha(alpha: Float) {
        scope.launch { repo.setBackgroundImageAlpha(alpha) }
    }

    fun useBackground(uri: Uri) {
        scope.launch {
            val imported = BackgroundImageStorage.importFromUri(context, uri, backgroundUri) ?: return@launch
            repo.setBackgroundImageUri(imported.toString())
            enhancedBlurPromptVisible = shouldPromptStartupEnhancedAdvancedBlur(
                advancedBlurAvailable = isAdvancedGlassBackendSupported(Build.VERSION.SDK_INT),
                enhancedAdvancedBlurEnabled = stored.enhancedBlur.value,
                backgroundImageImported = true
            )
        }
    }

    fun clearBackground() {
        draggedBlur = null
        draggedAlpha = null
        scope.launch {
            BackgroundImageStorage.deleteManagedBackground(context, backgroundUri)
            repo.setBackgroundImageUri(null)
        }
    }

    fun answerEnhancedBlurPrompt(enable: Boolean) {
        enhancedBlurPromptVisible = false
        if (enable) scope.launch { repo.setEnhancedAdvancedBlurEnabled(true) }
    }

    private suspend fun followStored() = coroutineScope {
        launch {
            snapshotFlow { scaleRange.value.normalize(stored.uiScale.value) }
                .collect { if (!chosenScale.floatValue.isAbout(it)) chosenScale.floatValue = it }
        }
        launch {
            snapshotFlow { stored.backgroundBlur.value }.collect { if (draggedBlur?.isAbout(it) == true) draggedBlur = null }
        }
        launch {
            snapshotFlow { stored.backgroundAlpha.value }.collect { if (draggedAlpha?.isAbout(it) == true) draggedAlpha = null }
        }
    }

    companion object {
        @Composable
        fun remember(repo: SettingsRepository): StartupPersonalization {
            val context = LocalContext.current
            val configuration = LocalConfiguration.current
            val scope = rememberStorageSafeScope()
            val stored = StartupStoredLook(
                uiScale = repo.uiDensityScaleFlow.collectAsStateWithLifecycle(initialValue = 1f),
                backgroundUri = repo.backgroundImageUriFlow.collectAsStateWithLifecycle(initialValue = null),
                backgroundBlur = repo.backgroundImageBlurFlow.collectAsStateWithLifecycle(initialValue = 0f),
                backgroundAlpha = repo.backgroundImageAlphaFlow.collectAsStateWithLifecycle(initialValue = 0.3f),
                enhancedBlur = repo.enhancedAdvancedBlurEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
            )
            val range = rememberUpdatedState(
                UiDensityScalePreference.forDevice(configuration.smallestScreenWidthDp, configuration.uiMode)
            )
            val chosenScale = rememberSaveable { mutableFloatStateOf(range.value.normalize(stored.uiScale.value)) }
            val blurPrompt = rememberSaveable { mutableStateOf(false) }
            val state = remember(context, repo) {
                StartupPersonalization(context, repo, scope, stored, range, chosenScale, blurPrompt)
            }
            LaunchedEffect(state) { state.followStored() }
            return state
        }
    }
}

private fun Float.isAbout(other: Float): Boolean = (this - other).absoluteValue < 0.001f
