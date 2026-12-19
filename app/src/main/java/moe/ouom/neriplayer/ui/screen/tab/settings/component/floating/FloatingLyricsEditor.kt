package moe.ouom.neriplayer.ui.screen.tab.settings.component.floating

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.core.player.lyrics.FloatingLyricsOverlayManager
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences

/**
 * 未保存的草稿和"是否仍在调整"。单独成类是为了能放进 ViewModel，
 * 平板转屏切换单栏/分栏时页面重建也不丢正在进行的实景调整
 */
@Stable
internal class FloatingLyricsDraft {
    var value by mutableStateOf<FloatingLyricsPreferences?>(null)
    var editing by mutableStateOf(false)
}

/** 拖动滑块时只改草稿和实时悬浮窗，松手才写仓库，避免拖动中频繁写 DataStore */
@Stable
internal class FloatingLyricsEditor(
    val committed: FloatingLyricsPreferences,
    private val draft: FloatingLyricsDraft,
    private val onPreferencesChange: (FloatingLyricsPreferences) -> Unit,
    private val onOverlayPreview: (FloatingLyricsPreferences) -> Unit
) {
    val preview: FloatingLyricsPreferences
        get() = draft.value?.copy(lineSpacingScale = committed.lineSpacingScale) ?: committed

    // 基于 preview 而不是 committed：刚松手的滑块值可能还没被仓库回推，不能被这次开关覆盖回去
    fun update(transform: (FloatingLyricsPreferences) -> FloatingLyricsPreferences) {
        onPreferencesChange(transform(preview).normalized())
    }

    fun drag(transform: (FloatingLyricsPreferences) -> FloatingLyricsPreferences) {
        val next = transform(preview).normalized()
        draft.value = next
        draft.editing = true
        onOverlayPreview(next)
    }

    // 草稿保留到仓库回推新值，避免松手瞬间滑块弹回旧值
    fun commitDrag() {
        draft.editing = false
        draft.value?.let(onPreferencesChange)
    }

    fun discardDraft() {
        draft.editing = false
        draft.value = null
        onOverlayPreview(committed)
    }
}

@Composable
internal fun rememberFloatingLyricsEditor(
    preferences: FloatingLyricsPreferences,
    onPreferencesChange: (FloatingLyricsPreferences) -> Unit,
    onOverlayPreview: (FloatingLyricsPreferences) -> Unit = FloatingLyricsOverlayManager::updatePreferences,
    draft: FloatingLyricsDraft = remember { FloatingLyricsDraft() }
): FloatingLyricsEditor {
    val committed = remember(preferences) { preferences.normalized() }
    // 写入是异步的：上一次松手的回推可能在下一次拖动途中才到，调整中的草稿不能被它清掉
    LaunchedEffect(committed, draft) {
        if (!draft.editing) draft.value = null
    }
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
