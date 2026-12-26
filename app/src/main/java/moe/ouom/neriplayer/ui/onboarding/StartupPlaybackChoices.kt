package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.region.contentRegionOf
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 引导页里能改的播放设置；进入引导页就开始读，翻到那一步时已经是存下来的值 */
@Stable
internal class StartupPlaybackChoices private constructor(
    private val repo: SettingsRepository,
    private val scope: CoroutineScope,
    layout: State<PlaybackControlLayoutPreferences>,
    fontScales: State<LyricFontScales>,
    immersive: State<Boolean>,
    switchesSource: State<Boolean>,
    fallsBackToLocal: State<Boolean>,
    private val savedLocalOnly: State<Boolean>
) {
    val layout: PlaybackControlLayoutPreferences by layout
    val fontScales: LyricFontScales by fontScales
    val immersive: Boolean by immersive
    val switchesSource: Boolean by switchesSource
    val fallsBackToLocal: Boolean by fallsBackToLocal
    private var chosenLocalOnly by mutableStateOf<Boolean?>(null)

    /** 点下去就算数，不等写进设置，否则马上点下一步还会被问要不要登录 */
    val localOnly: Boolean get() = chosenLocalOnly ?: savedLocalOnly.value

    fun changeLayout(preferences: PlaybackControlLayoutPreferences) {
        scope.launch { repo.setPlaybackControlLayoutPreferences(preferences) }
    }

    fun changeFontScale(target: LyricFontScaleTarget, scale: Float) {
        scope.launch { repo.setLyricFontScale(target, scale) }
    }

    fun changeImmersive(enabled: Boolean) {
        scope.launch { repo.setNowPlayingImmersiveMode(enabled) }
    }

    fun changeRegion(international: Boolean) {
        scope.launch { repo.setContentRegion(contentRegionOf(international)) }
    }

    fun changeSourceFallback(enabled: Boolean) {
        scope.launch { repo.setNeteasePlaybackSourceFallback(enabled) }
    }

    fun changeLocalOnly(enabled: Boolean) {
        chosenLocalOnly = enabled
        scope.launch { repo.setLocalOnlyMode(enabled) }
    }

    companion object {
        @Composable
        fun remember(repo: SettingsRepository): StartupPlaybackChoices {
            val scope = rememberStorageSafeScope()
            val layout = repo.playbackControlLayoutPreferencesFlow
                .collectAsStateWithLifecycle(repo.defaultPlaybackControlLayoutPreferences)
            val fontScales = repo.lyricFontScalesFlow.collectAsStateWithLifecycle(repo.defaultLyricFontScales)
            val immersive = repo.nowPlayingImmersiveModeFlow.collectAsStateWithLifecycle(initialValue = false)
            val switchesSource = repo.neteaseAutoSourceSwitchFlow.collectAsStateWithLifecycle(initialValue = false)
            val fallsBackToLocal = repo.neteaseLocalSourceFallbackFlow.collectAsStateWithLifecycle(initialValue = false)
            val localOnly = repo.localOnlyModeFlow.collectAsStateWithLifecycle(initialValue = false)
            return remember(repo) {
                StartupPlaybackChoices(repo, scope, layout, fontScales, immersive, switchesSource, fallsBackToLocal, localOnly)
            }
        }
    }
}
