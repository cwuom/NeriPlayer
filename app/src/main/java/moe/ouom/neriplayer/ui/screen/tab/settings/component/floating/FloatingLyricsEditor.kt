package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences

/** 拖动滑块时只改草稿和实时悬浮窗，松手才写仓库，避免拖动中频繁写 DataStore */
@Stable
internal class FloatingLyricsEditor(
    val committed: FloatingLyricsPreferences,
    private val draft: MutableState<FloatingLyricsPreferences?>,
    private val onPreferencesChange: (FloatingLyricsPreferences) -> Unit,
    private val onOverlayPreview: (FloatingLyricsPreferences) -> Unit
) {
    val preview: FloatingLyricsPreferences
        get() = draft.value ?: committed

    // 基于 preview 而不是 committed：刚松手的滑块值可能还没被仓库回推，不能被这次开关覆盖回去
    fun update(transform: (FloatingLyricsPreferences) -> FloatingLyricsPreferences) {
        onPreferencesChange(transform(preview).normalized())
    }

    fun drag(transform: (FloatingLyricsPreferences) -> FloatingLyricsPreferences) {
        val next = transform(preview).normalized()
        draft.value = next
        onOverlayPreview(next)
    }

    // 草稿保留到仓库回推新值，避免松手瞬间滑块弹回旧值
    fun commitDrag() {
        draft.value?.let(onPreferencesChange)
    }

    fun discardDraft() {
        draft.value = null
        onOverlayPreview(committed)
    }
}

@Composable
internal fun rememberFloatingLyricsEditor(
    preferences: FloatingLyricsPreferences,
    onPreferencesChange: (FloatingLyricsPreferences) -> Unit,
    onOverlayPreview: (FloatingLyricsPreferences) -> Unit = FloatingLyricsOverlayManager::updatePreferences
): FloatingLyricsEditor {
    val committed = remember(preferences) { preferences.normalized() }
    val draft = remember { mutableStateOf<FloatingLyricsPreferences?>(null) }
    LaunchedEffect(committed) { draft.value = null }
    val latestOnChange by rememberUpdatedState(onPreferencesChange)
    val latestOnOverlayPreview by rememberUpdatedState(onOverlayPreview)
    return remember(committed, draft) {
        FloatingLyricsEditor(
            committed = committed,
            draft = draft,
            onPreferencesChange = { latestOnChange(it) },
            onOverlayPreview = { latestOnOverlayPreview(it) }
        )
    }
}
