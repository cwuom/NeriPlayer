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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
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

/**
 * 一个列表里最近放过的那首。[hint] 是它那一行的小标签（听到 12:30、上次播放）。
 *
 * 列表刚换过、还没在新的里面查完时 [checked] 是 false：小标签先留着，免得闪一下，但不能按它跳
 */
@Immutable
internal class LastPlayedSong(
    val stableKey: String, private val hint: String?, val checked: Boolean = true
) {
    fun hintFor(songKey: String): String? = hint.takeIf { songKey == stableKey }
}

/** 在 [among] 里查出来的。[resumeMs] 是再放时从哪里接上，从头放时是 0 */
private class LastPlay(val among: List<SongItem>, val song: SongItem, val resumeMs: Long)

/** 历史和歌单都可能有几千首，放到后台去比 */
private fun lastPlayIn(
    songs: List<SongItem>,
    rowKey: ((SongItem) -> Any?)?,
    toCome: ((SongItem) -> Boolean)?
): Flow<LastPlay?> = rememberedPositions.map { positionOf ->
    AppContainer.playHistoryRepo.lastPlayedAmong(songs, rowKey, toCome)?.let {
        // 放的是视频的某一P时，整个视频以前听到的位置对不上，不写时间
        LastPlay(songs, it.song, if (it.whole) it.song.resumablePositionMs(positionOf(it.song)) else 0L)
    }
}.flowOn(Dispatchers.Default)

/**
 * 还没查完，或者 [songs] 里一首也没放过时是 null。
 *
 * 列表里一行不止对应一首时给 [rowKey]，得到的值相同就算同一行，比如 B 站的一行是整个视频，放的是其中一P。
 * 列表还没加载完时给 [toCome]，它认得出后面才加载的歌。上次放的是这样一首时也是 null，不拿更早放过的顶替
 */
@Composable
internal fun rememberLastPlayedSong(
    songs: List<SongItem>,
    playing: SongItem? = songPlayingNow(),
    rowKey: ((SongItem) -> Any?)? = null,
    toCome: ((SongItem) -> Boolean)? = null
): LastPlayedSong? {
    val listed = remember(songs) { songs }
    val found by remember(listed, rowKey, toCome) { lastPlayIn(listed, rowKey, toCome) }.collectAsStateWithLifecycle(null)
    val last = found ?: return null
    val nowPlaying = stringResource(CoreCommonR.string.player_now_playing)
    // 正在放的那首不写成“上次播放/听到 xx:xx”，直接标成正在播放
    val hint = if (last.song.isRowOf(playing, rowKey)) nowPlaying else last.hintText()
    val checked = last.among === listed
    return remember(last, hint, checked) { LastPlayedSong(last.song.stableKey(), hint, checked) }
}

private fun SongItem.isRowOf(playing: SongItem?, rowKey: ((SongItem) -> Any?)?): Boolean {
    val key = rowKey?.invoke(this) ?: return sameIdentityAs(playing)
    return playing != null && key == rowKey(playing)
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
 * 那首本来就看得见、用户已经自己滑开或者在搜索、或者是打开以后才点的，都留在原处。
 *
 * [itemsBefore] 是列表里歌曲前面有几项。[searching] 时列表里只有搜到的歌，和 [songs] 对不上。
 * [locating] 时是从歌词结果跳过来找某一首的，要停在那首。
 * [refreshing] 时 [songs] 是以前存下的，新的还在路上：先按旧的跳，不让人干等；新的到了再核对一次，
 * 上次放的换成了另一首、列表也没人动过，就跳到那首
 */
@Composable
internal fun AutoScrollToLastPlayedOnce(
    listState: LazyListState,
    lastPlayed: LastPlayedSong?,
    songs: List<SongItem>,
    itemsBefore: Int,
    scrollKey: Any?,
    searching: Boolean = false,
    locating: Boolean = false,
    refreshing: Boolean = false,
    currentSong: StateFlow<SongItem?> = PlayerManager.currentSongFlow
) {
    val songAtOpening = rememberSaveable(scrollKey) { currentSong.value?.stableKey().orEmpty() }
    var settled by rememberSaveable(scrollKey) { mutableStateOf(false) }
    val jumped = remember(scrollKey, listState) { mutableStateOf<ListPlace?>(null) }
    // 用户一滑就作罢，哪怕这时还没查到上次放的是哪首，后来又滑回了顶上。自己跳的那一下当场就完，这里看不到
    LaunchedEffect(scrollKey, listState) {
        snapshotFlow { listState.isScrollInProgress }.first { it }
        settled = true
    }
    // 点了歌也作罢，去别的页面点的也算。不看历史：点的歌它要过一会儿才记下，一直在放的那首又会随着进度变成刚放过的
    LaunchedEffect(scrollKey, currentSong) {
        val loaded = currentSong.filterNotNull()
        // App 刚启动时播放器还没准备好，先来的是恢复出来的那首，不是点的
        val before = songAtOpening.ifEmpty { loaded.first().stableKey() }
        loaded.first { it.stableKey() != before }
        settled = true
    }
    LaunchedEffect(lastPlayed?.stableKey, lastPlayed?.checked, songs, itemsBefore, listState, searching, locating, refreshing) {
        if (searching || locating) settled = true
        if (settled || lastPlayed?.checked != true) return@LaunchedEffect
        val index = songs.indexOfFirst { it.stableKey() == lastPlayed.stableKey }
        if (index < 0) return@LaunchedEffect
        val item = index + itemsBefore
        // 等列表把歌排出来，才知道那首是不是已经看得见。跳过以后又换了歌的，下一帧才按新的排好
        if (jumped.value != null) withFrameNanos { }
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > item }
        if (settled) return@LaunchedEffect
        val there = listState.isTouched(jumped.value) || listState.layoutInfo.showsWhole(item) ||
            listState.holdAtTop(item) { jumped.value = it }
        if (there && !refreshing) settled = true
    }
}

/** 列表停在哪：最上面那一项和它被滚掉了多少。前面插进新歌时那一项还是它 */
private data class ListPlace(val key: Any?, val offset: Int)

private fun LazyListState.place() =
    ListPlace(layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItemIndex }?.key, firstVisibleItemScrollOffset)

/** 列表既不在顶上，也不在 [jumped]，就是用户自己滑过了 */
private fun LazyListState.isTouched(jumped: ListPlace?): Boolean =
    isScrollInProgress || canScrollBackward && place() != jumped

/**
 * 返回重进时详情页可能先拿到旧列表，随后又换成加载态，列表一收缩位置就被挤回顶部。
 * 所以连续几帧都停在 [item] 才算到位，没到位的等下一次歌曲来了再滚。用户上手滑了就让给他
 */
private suspend fun LazyListState.holdAtTop(item: Int, onJump: (ListPlace) -> Unit): Boolean {
    var stableFrames = 0
    repeat(SCROLL_MAX_ATTEMPTS) {
        if (isScrollInProgress) return true
        if (!isAtScrollTarget(item)) {
            scrollToItem(item)
            onJump(place())
        }
        withFrameNanos { }
        stableFrames = if (isAtScrollTarget(item) && layoutInfo.totalItemsCount > item) stableFrames + 1 else 0
        if (stableFrames >= SCROLL_STABLE_FRAMES) return true
    }
    return false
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
