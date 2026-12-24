package moe.ouom.neriplayer.ui.screen.lyrics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme

/** 翻译和注音的显示状态：点按立即生效，写入设置失败时退回已保存的值 */
@Stable
internal class LyricsSecondaryLineState(
    private val persistedMode: State<LyricsSecondaryLineMode>,
    val hasTranslation: Boolean,
    val hasPhonetic: Boolean,
    private val scope: CoroutineScope,
    private val writeMutex: Mutex = Mutex(),
    private val persist: suspend (LyricsSecondaryLineMode) -> Unit
) {
    private var requestedMode by mutableStateOf<LyricsSecondaryLineMode?>(null)
    private var pendingWrites by mutableIntStateOf(0)

    val mode: LyricsSecondaryLineMode get() = requestedMode ?: persistedMode.value

    fun clearRequest() {
        requestedMode = null
    }

    /** 设置已经追上请求后不再覆盖它，其他入口的修改才能显示出来 */
    suspend fun followPersistedMode() {
        snapshotFlow { pendingWrites == 0 && requestedMode == persistedMode.value }
            .collect { settled -> if (settled) requestedMode = null }
    }

    fun selectNext() {
        val nextMode = nextLyricsSecondaryLineMode(mode, hasTranslation, hasPhonetic)
        requestedMode = nextMode
        pendingWrites++
        scope.launch {
            try {
                writeMutex.withLock {
                    if (requestedMode == nextMode) persist(nextMode)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (requestedMode == nextMode) requestedMode = null
                NPLogger.w("LyricsScreen", "secondary lyric mode update failed", error)
            } finally {
                pendingWrites--
            }
        }
    }
}

@Composable
internal fun rememberLyricsSecondaryLineState(
    songKey: String?,
    persistedMode: LyricsSecondaryLineMode,
    hasTranslation: Boolean,
    hasPhonetic: Boolean,
    settings: SettingsRepository
): LyricsSecondaryLineState {
    val scope = rememberCoroutineScope()
    val latestPersistedMode = rememberUpdatedState(persistedMode)
    // 换歌会换一份状态，但上一首没写完的设置还在路上；共用一把锁，后点的才不会被先点的盖掉
    val writeMutex = remember { Mutex() }
    val state = remember(songKey, hasTranslation, hasPhonetic) {
        LyricsSecondaryLineState(latestPersistedMode, hasTranslation, hasPhonetic, scope, writeMutex, settings::saveLyricsSecondaryLineMode)
    }
    LaunchedEffect(state) { state.followPersistedMode() }
    return state
}

private suspend fun SettingsRepository.saveLyricsSecondaryLineMode(mode: LyricsSecondaryLineMode) {
    if (mode != LyricsSecondaryLineMode.NONE) {
        setLyricTranslationUsePhonetic(mode == LyricsSecondaryLineMode.PHONETIC)
    }
    setShowLyricTranslation(mode != LyricsSecondaryLineMode.NONE)
}

@Composable
internal fun LyricsSecondaryLineCapsule(visible: Boolean, sourceKey: String?, state: LyricsSecondaryLineState) {
    val modeDescription = stringResource(
        when (state.mode) {
            LyricsSecondaryLineMode.TRANSLATION -> CoreCommonR.string.lyrics_secondary_mode_translation
            LyricsSecondaryLineMode.PHONETIC -> CoreCommonR.string.lyrics_secondary_mode_phonetic
            LyricsSecondaryLineMode.NONE -> CoreCommonR.string.lyrics_secondary_mode_none
        }
    )
    key(sourceKey) {
        val capsuleVisibility = remember { MutableTransitionState(false) }
        LaunchedEffect(capsuleVisibility, visible) {
            capsuleVisibility.targetState = visible
        }
        AnimatedVisibility(
            visibleState = capsuleVisibility,
            enter = fadeIn(animationSpec = tween(durationMillis = 700)),
            exit = ExitTransition.None
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (state.mode == LyricsSecondaryLineMode.NONE) {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                            } else {
                                LocalNeriTargetColorScheme.current.primary.copy(alpha = 0.15f)
                            }
                        )
                        .clickable(role = Role.Button, onClick = state::selectNext)
                        .semantics { stateDescription = modeDescription }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (state.hasTranslation) {
                            Text(
                                text = stringResource(CoreCommonR.string.lyrics_translation_short),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (state.mode == LyricsSecondaryLineMode.TRANSLATION) {
                                    LocalNeriTargetColorScheme.current.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                }
                            )
                        }
                        if (state.hasTranslation && state.hasPhonetic) {
                            Text(
                                text = "/",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                            )
                        }
                        if (state.hasPhonetic) {
                            Text(
                                text = stringResource(CoreCommonR.string.lyrics_phonetic_short),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (state.mode == LyricsSecondaryLineMode.PHONETIC) {
                                    LocalNeriTargetColorScheme.current.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    if (visible) {
        Spacer(modifier = Modifier.height(4.dp))
    }
}
