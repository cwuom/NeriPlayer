package moe.ouom.neriplayer.ui.component.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository

/** 面板关掉的同时也可能在保存，写设置不能跟着面板一起取消。 */
private val styleWrites = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** 图片样式和带不带翻译都存在设置里，这次怎么调，下次打开还是这样。 */
@Composable
fun SavedStyleLyricShareSheet(
    song: SongItem,
    lyrics: List<LyricEntry>,
    translatedLyrics: List<LyricEntry>,
    initialLine: LyricEntry,
    queue: List<SongItem>,
    onDismiss: () -> Unit,
    onShowMessage: (String) -> Unit,
    settings: SettingsRepository = AppContainer.settingsRepo,
    exportLyrics: List<LyricEntry> = lyrics,
    lyricOffsetMs: Long = 0L,
    lrcExporter: LyricLrcExporter? = null
) {
    val saved: LyricCardStyle? by settings.lyricCardStyleFlow.collectAsStateWithLifecycle(initialValue = null)
    // 读到上次的样式再打开，否则会先闪一下默认样式
    val cardStyle = saved ?: return
    LyricShareSheet(
        song = song,
        lyrics = lyrics,
        initialLine = initialLine,
        queue = queue,
        cardStyle = cardStyle,
        onCardStyleChange = { style -> styleWrites.launch { settings.setLyricCardStyle(style) } },
        onDismiss = onDismiss,
        translatedLyrics = translatedLyrics,
        onShowMessage = onShowMessage,
        exportLyrics = exportLyrics,
        lyricOffsetMs = lyricOffsetMs,
        lrcExporter = lrcExporter
    )
}
