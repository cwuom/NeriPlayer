package moe.ouom.neriplayer.ui.tv.collection

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.tv.component.TvButton
import moe.ouom.neriplayer.ui.tv.component.TvCover
import moe.ouom.neriplayer.ui.tv.component.TvLine
import moe.ouom.neriplayer.ui.tv.component.TvLoading
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvMore
import moe.ouom.neriplayer.ui.tv.component.TvNotice
import moe.ouom.neriplayer.ui.tv.component.TvRetryMore
import moe.ouom.neriplayer.ui.tv.component.TvSongRow
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.component.nearEnd
import moe.ouom.neriplayer.ui.tv.component.rememberTvPaging
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvEnvironment
import moe.ouom.neriplayer.ui.util.rememberOnlineSongRowCoverUrl

private val HeroWidth = 236.dp
private val HeaderCover = 76.dp
private val HeaderCoverTall = 104.dp

/** 比这更窄时，封面、歌单名和两个按钮排不进同一行 */
private val HeaderRowWidth = 760.dp

/** 左边一栏的按钮和屏幕底边之间留的空 */
private val HeroBottom = 28.dp

/** 比这更窄或更矮时，左边一栏放不下封面和两个按钮，改成上下排 */
private val TwoColumnWidth = 640.dp
private val TwoColumnHeight = 430.dp

/** 左边封面和播放按钮，右边歌曲列表；左右键在两栏之间走 */
@Composable
internal fun TvCollectionPage(collection: TvCollection) {
    val tv = LocalTv.current
    val source = rememberTvCollection(collection, tv.offlineMode)
    val content = source.content
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= TwoColumnWidth && maxHeight >= TwoColumnHeight) {
            Row(Modifier.fillMaxSize().padding(start = TvMetrics.edge, top = TvMetrics.top)) {
                TvCollectionHero(collection, content, Modifier.width(HeroWidth))
                Box(Modifier.weight(1f).fillMaxHeight().padding(start = 28.dp)) { TvCollectionBody(collection, source) }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(top = TvMetrics.top)) {
                TvCollectionHeader(collection, content, buttonsBelow = this@BoxWithConstraints.maxWidth < HeaderRowWidth)
                Box(Modifier.weight(1f).fillMaxWidth().padding(start = TvMetrics.edge - 14.dp)) { TvCollectionBody(collection, source) }
            }
        }
    }
}

@Composable
private fun TvCollectionBody(collection: TvCollection, source: TvCollectionSource) {
    val tv = LocalTv.current
    val content = source.content
    when {
        content.songs.isNotEmpty() -> TvCollectionSongs(collection, content, source.more)
        content.loading -> TvLoading()
        content.error != null -> TvNotice(
            title = stringResource(AppR.string.playlist_error_title),
            message = content.error.asString(),
            action = { TvButton(stringResource(AppR.string.home_feed_retry), source.retry, focusKey = "retry") }
        )
        else -> TvNotice(
            title = stringResource(AppR.string.tv_collection_empty),
            action = { TvButton(stringResource(CoreCommonR.string.action_back), { tv.navigator.back() }, focusKey = "back") }
        )
    }
}

/** 地方窄时封面缩成一小块，和播放按钮排在列表上面。再窄一些就把按钮放到歌单名下面，名字才看得全 */
@Composable
private fun TvCollectionHeader(collection: TvCollection, content: TvCollectionContent, buttonsBelow: Boolean) = Row(
    modifier = Modifier.fillMaxWidth().focusGroup().padding(start = TvMetrics.edge, end = TvMetrics.edge, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp)
) {
    val cover = if (buttonsBelow) HeaderCoverTall else HeaderCover
    TvCover(content.coverUrl ?: collection.coverUrl, cover, Modifier.size(cover))
    Column(Modifier.weight(1f)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            TvLine(content.title ?: collection.title, TvText.section, scrolling = true)
            TvLine(songCountText(content), TvText.label, alpha = 0.7f)
        }
        if (buttonsBelow) FlowRow(
            Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
        ) { TvHeaderButtons(collection, content) }
    }
    if (!buttonsBelow) TvHeaderButtons(collection, content)
}

@Composable
private fun TvHeaderButtons(collection: TvCollection, content: TvCollectionContent) {
    if (content.songs.isEmpty() && !content.loading) return
    TvCollectionPlay(collection, content, Modifier)
    TvCollectionShuffle(collection, content, Modifier)
}

@Composable
private fun songCountText(content: TvCollectionContent): String =
    if (content.total > 0) pluralStringResource(AppR.plurals.library_song_count, content.total, content.total) else ""

@Composable
private fun TvCollectionPlay(collection: TvCollection, content: TvCollectionContent, modifier: Modifier) {
    val tv = LocalTv.current
    TvButton(
        text = stringResource(CoreCommonR.string.player_play_all),
        icon = Icons.Rounded.PlayArrow,
        focusKey = "play_all",
        enabled = content.songs.isNotEmpty(),
        modifier = modifier,
        onClick = {
            // 上一次点过随机播放的话，这里要按歌单原来的顺序放
            PlayerManager.setShuffle(false)
            tv.playCollection(collection, content, 0, askForPart = false)
        }
    )
}

@Composable
private fun TvCollectionShuffle(collection: TvCollection, content: TvCollectionContent, modifier: Modifier) {
    val tv = LocalTv.current
    TvButton(
        text = stringResource(CoreCommonR.string.player_shuffle_play),
        icon = Icons.Rounded.Shuffle,
        focusKey = "shuffle",
        enabled = content.songs.isNotEmpty(),
        modifier = modifier,
        onClick = {
            PlayerManager.setShuffle(true)
            tv.playCollection(collection, content, content.songs.indices.random(), askForPart = false)
        }
    )
}

/** 歌单名和按钮要占多高就占多高，剩下的都给封面，按钮不会顶到屏幕底边 */
@Composable
private fun TvCollectionHero(collection: TvCollection, content: TvCollectionContent, modifier: Modifier) {
    val cover = content.coverUrl ?: collection.coverUrl
    Column(modifier.fillMaxHeight().padding(bottom = HeroBottom).focusGroup()) {
        TvCover(cover, HeroWidth, Modifier.weight(1f, fill = false).aspectRatio(1f), shape = TvMetrics.cardShape)
        Text(
            text = content.title ?: collection.title,
            style = TvText.section,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 12.dp).semantics { heading() }
        )
        TvLine(
            text = songCountText(content),
            style = TvText.label, alpha = 0.7f, modifier = Modifier.padding(top = 2.dp)
        )
        // 歌曲还没到时先占好位置，封面不会忽大忽小
        if (content.songs.isNotEmpty() || content.loading) {
            Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TvCollectionPlay(collection, content, Modifier.fillMaxWidth())
                TvCollectionShuffle(collection, content, Modifier.fillMaxWidth())
            }
        }
    }
}

/** 整单播放时不逐个问分段，点中某一首时才问 */
private fun TvEnvironment.playCollection(
    collection: TvCollection,
    content: TvCollectionContent,
    index: Int,
    askForPart: Boolean
) {
    val videos = content.videos
    when {
        videos == null -> play(content.songs, index, collection.sourceRoute)
        askForPart -> playBili(videos, index, collection.sourceRoute)
        else -> playVideos(videos, index, collection.sourceRoute)
    }
}

@Composable
private fun TvCollectionSongs(collection: TvCollection, content: TvCollectionContent, more: TvMore) {
    val tv = LocalTv.current
    val state = rememberLazyListState()
    val playing by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val playingKey = remember(playing) { playing?.stableKey() }
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val songKeys = remember(content.songs) { uniqueSongKeys(content.songs) }
    val count = content.songs.size
    val paging = rememberTvPaging(collection.key, count, more, state::nearEnd)
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().focusRestorer(),
        contentPadding = PaddingValues(start = 6.dp, end = TvMetrics.edge, top = 6.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        itemsIndexed(content.songs, key = { index, _ -> songKeys[index] }) { index, song ->
            TvSongRow(
                song = song,
                coverUrl = rememberOnlineSongRowCoverUrl(song, downloads),
                index = index + 1,
                playing = playingKey != null && song.stableKey() == playingKey,
                modifier = with(paging) { Modifier.landing(index) },
                focusKey = songKeys[index],
                onClick = { tv.playCollection(collection, content, index, askForPart = true) },
                onLongClick = { tv.showSongMenu(song) }
            )
        }
        if (paging.stalled && more.available) item(key = "retry_more") { TvRetryMore(paging, count, more) }
    }
}

/** 同一首歌在歌单里出现几次时，给后面的加上序号 */
internal fun uniqueSongKeys(songs: List<SongItem>): List<String> {
    val seen = HashMap<String, Int>(songs.size * 2)
    return songs.map { song ->
        val key = song.stableKey()
        val count = seen.merge(key, 1, Int::plus) ?: 1
        if (count == 1) key else "$key#$count"
    }
}
