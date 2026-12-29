package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.util.format.formatDurationSec

/** 列表里上次播放的那一首，以及副标题上显示的标记（上次听到 12:30 / 上次播放） */
internal data class LastPlayedSong(
    val index: Int,
    val songId: Long,
    val stableKey: String,
    val markerText: String
)

@Composable
internal fun rememberLastPlayedSong(songs: List<SongItem>): LastPlayedSong? {
    val history by AppContainer.playHistoryRepo.historyFlow.collectAsStateWithLifecycle()
    val resumeTemplate = stringResource(CoreCommonR.string.podcast_resume_at)
    val lastPlayedLabel = stringResource(CoreCommonR.string.playlist_last_played)
    val found = remember(songs, history) { AppContainer.playHistoryRepo.lastPlayedAmong(songs) }
    return remember(found, songs, resumeTemplate, lastPlayedLabel) {
        found?.let { entry ->
            val song = songs.getOrNull(entry.index) ?: return@let null
            val markerText = if (entry.positionMs > 0L) {
                resumeTemplate.format(formatDurationSec((entry.positionMs / 1000L).toInt()))
            } else {
                lastPlayedLabel
            }
            LastPlayedSong(entry.index, song.id, song.stableKey(), markerText)
        }
    }
}

/** 打开列表后只跳一次，之后用户自己滚到别处或历史更新都不再拉回来 */
@Composable
internal fun AutoScrollToLastPlayedOnce(
    listState: LazyListState,
    targetIndex: Int?,
    itemCount: Int,
    itemOffset: Int,
    scrollKey: Any?
) {
    var jumped by rememberSaveable(scrollKey) { mutableStateOf(false) }
    LaunchedEffect(targetIndex, itemCount, jumped) {
        if (jumped || targetIndex == null || itemCount <= 0 || targetIndex !in 0 until itemCount) return@LaunchedEffect
        jumped = true
        listState.scrollToItem((targetIndex + itemOffset).coerceAtLeast(0))
    }
}
