package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.progress.resumablePositionMs
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.viewmodel.podcast.rememberedPositions
import moe.ouom.neriplayer.util.format.formatDuration

/** 一个列表里最近放过的那首。[hint] 是它那一行的小标签（听到 12:30、上次播放） */
@Immutable
internal class LastPlayedSong(val stableKey: String, val playedAt: Long, private val hint: String?) {
    fun hintFor(songKey: String): String? = hint.takeIf { songKey == stableKey }
}

/** [resumeMs] 是再放时从哪里接上，从头放时是 0 */
private class LastPlay(val song: SongItem, val playedAt: Long, val resumeMs: Long)

/** 历史和歌单都可能有几千首，放到后台去比 */
private fun lastPlayIn(songs: List<SongItem>): Flow<LastPlay?> = rememberedPositions.map { positionOf ->
    AppContainer.playHistoryRepo.lastPlayedAmong(songs)?.let {
        LastPlay(it.song, it.playedAt, it.song.resumablePositionMs(positionOf(it.song)))
    }
}.flowOn(Dispatchers.Default)

/** 还没查完，或者 [songs] 里一首也没放过时是 null */
@Composable
internal fun rememberLastPlayedSong(songs: List<SongItem>, playing: SongItem? = songPlayingNow()): LastPlayedSong? {
    val found by remember(songs) { lastPlayIn(songs) }.collectAsStateWithLifecycle(null)
    val last = found ?: return null
    // 正在放的那首位置一直在走，标着的只会是旧的；这一行已经高亮，不用再标
    val hint = if (last.song.sameIdentityAs(playing)) null else last.hintText()
    return remember(last, hint) { LastPlayedSong(last.song.stableKey(), last.playedAt, hint) }
}

/** 暂停时是 null */
@Composable
private fun songPlayingNow(): SongItem? {
    val current by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val playing by PlayerManager.isPlayingFlow.collectAsStateWithLifecycle()
    return current.takeIf { playing }
}

@Composable
private fun LastPlay.hintText(): String =
    if (resumeMs > 0L) stringResource(CoreCommonR.string.podcast_resume_at, formatDuration(resumeMs))
    else stringResource(CoreCommonR.string.playlist_last_played)

/**
 * 打开列表后把上次放的那首放到列表第一位。只跳一次。
 *
 * 那首本来就看得见、用户已经自己滑开、或者是打开以后才点的，都留在原处。
 * 返回重进时详情页可能先拿到旧列表，随后又换成加载态；只有连续几帧真的停在
 * 目标行才算完成，避免列表收缩把位置挤回顶部后不再定位。
 *
 * [itemsBefore] 是列表里歌曲前面有几项
 */
@Composable
internal fun AutoScrollToLastPlayedOnce(
    listState: LazyListState,
    lastPlayed: LastPlayedSong?,
    songs: List<SongItem>,
    itemsBefore: Int,
    scrollKey: Any?
) {
    val openedAt = rememberSaveable(scrollKey) { System.currentTimeMillis() }
    var settled by rememberSaveable(scrollKey) { mutableStateOf(false) }
    LaunchedEffect(lastPlayed?.stableKey, songs, itemsBefore, listState) {
        if (settled || lastPlayed == null || lastPlayed.playedAt > openedAt) return@LaunchedEffect
        val index = songs.indexOfFirst { it.stableKey() == lastPlayed.stableKey }
        if (index < 0) return@LaunchedEffect
        val item = index + itemsBefore
        // 等列表把歌排出来，才知道那首是不是已经看得见
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > item }
        val untouched = !listState.canScrollBackward && !listState.isScrollInProgress
        if (!untouched || listState.layoutInfo.showsWhole(item)) {
            settled = true
            return@LaunchedEffect
        }
        var stableFrames = 0
        var attempts = 0
        while (!settled && attempts < SCROLL_MAX_ATTEMPTS) {
            if (!listState.isAtScrollTarget(item)) listState.scrollToItem(item)
            withFrameNanos { }
            attempts++
            val landed = listState.isAtScrollTarget(item)
            val hasEnoughItems = listState.layoutInfo.totalItemsCount > item
            if (landed && hasEnoughItems) stableFrames++ else stableFrames = 0
            if (stableFrames >= SCROLL_STABLE_FRAMES) settled = true
        }
    }
}

/** 目标在末尾滚不到顶时，滚到底也算到位 */
private fun LazyListState.isAtScrollTarget(index: Int): Boolean =
    firstVisibleItemIndex == index || (firstVisibleItemIndex < index && !canScrollForward)

private const val SCROLL_STABLE_FRAMES = 2
private const val SCROLL_MAX_ATTEMPTS = 12

/** 底部被迷你播放器盖住的部分不算看得见 */
private fun LazyListLayoutInfo.showsWhole(index: Int): Boolean {
    val row = visibleItemsInfo.firstOrNull { it.index == index } ?: return false
    return row.offset + row.size <= viewportEndOffset - afterContentPadding
}
