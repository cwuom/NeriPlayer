package moe.ouom.neriplayer.ui.bigscreen.collection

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
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigCover
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigLoading
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.bigscreen.component.BigNotice
import moe.ouom.neriplayer.ui.bigscreen.component.BigRetryMore
import moe.ouom.neriplayer.ui.bigscreen.component.BigSongRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.nearEnd
import moe.ouom.neriplayer.ui.bigscreen.component.rememberBigPaging
import moe.ouom.neriplayer.ui.bigscreen.component.rememberMoved
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.i18n.asString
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
internal fun BigCollectionPage(collection: BigCollection) {
    val screen = LocalBigScreen.current
    val source = rememberBigCollection(collection, screen.offlineMode)
    val content = source.content
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val songs = rememberMoved<Unit> { BigCollectionBody(collection, source) }
        if (maxWidth >= TwoColumnWidth && maxHeight >= TwoColumnHeight) {
            Row(Modifier.fillMaxSize().padding(start = BigMetrics.edge, top = BigMetrics.top)) {
                BigCollectionHero(collection, content, Modifier.width(HeroWidth))
                Box(Modifier.weight(1f).fillMaxHeight().padding(start = 28.dp)) { songs(Unit) }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(top = BigMetrics.top)) {
                BigCollectionHeader(collection, content, buttonsBelow = this@BoxWithConstraints.maxWidth < HeaderRowWidth)
                Box(Modifier.weight(1f).fillMaxWidth().padding(start = BigMetrics.edge - 14.dp)) { songs(Unit) }
            }
        }
    }
}

@Composable
private fun BigCollectionBody(collection: BigCollection, source: BigCollectionSource) {
    val screen = LocalBigScreen.current
    val content = source.content
    when {
        content.songs.isNotEmpty() -> BigCollectionSongs(collection, content, source.more)
        content.loading -> BigLoading()
        content.error != null -> BigNotice(
            title = stringResource(AppR.string.playlist_error_title),
            message = content.error.asString(),
            action = { BigButton(stringResource(AppR.string.home_feed_retry), source.retry, focusKey = "retry") }
        )
        else -> BigNotice(
            title = stringResource(AppR.string.tv_collection_empty),
            action = { BigButton(stringResource(CoreCommonR.string.action_back), { screen.navigator.back() }, focusKey = "back") }
        )
    }
}

/** 地方窄时封面缩成一小块，和播放按钮排在列表上面。再窄一些就把按钮放到歌单名下面，名字才看得全 */
@Composable
private fun BigCollectionHeader(collection: BigCollection, content: BigCollectionContent, buttonsBelow: Boolean) = Row(
    modifier = Modifier.fillMaxWidth().focusGroup().padding(start = BigMetrics.edge, end = BigMetrics.edge, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(14.dp)
) {
    val cover = if (buttonsBelow) HeaderCoverTall else HeaderCover
    BigCover(content.coverUrl ?: collection.coverUrl, cover, Modifier.size(cover))
    Column(Modifier.weight(1f)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            BigLine(content.title ?: collection.title, BigText.section, scrolling = true)
            BigLine(songCountText(content), BigText.label, alpha = 0.7f)
        }
        if (buttonsBelow) FlowRow(
            Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
        ) { BigHeaderButtons(collection, content) }
    }
    if (!buttonsBelow) BigHeaderButtons(collection, content)
}

@Composable
private fun BigHeaderButtons(collection: BigCollection, content: BigCollectionContent) {
    if (content.songs.isEmpty() && !content.loading) return
    BigCollectionPlay(collection, content, Modifier)
    BigCollectionShuffle(collection, content, Modifier)
}

@Composable
private fun songCountText(content: BigCollectionContent): String =
    if (content.total > 0) pluralStringResource(AppR.plurals.library_song_count, content.total, content.total) else ""

@Composable
private fun BigCollectionPlay(collection: BigCollection, content: BigCollectionContent, modifier: Modifier) {
    val screen = LocalBigScreen.current
    BigButton(
        text = stringResource(CoreCommonR.string.player_play_all),
        icon = Icons.Rounded.PlayArrow,
        focusKey = "play_all",
        enabled = content.songs.isNotEmpty(),
        modifier = modifier,
        onClick = {
            // 上一次点过随机播放的话，这里要按歌单原来的顺序放
            PlayerManager.setShuffle(false)
            screen.playCollection(collection, content, 0, askForPart = false)
        }
    )
}

@Composable
private fun BigCollectionShuffle(collection: BigCollection, content: BigCollectionContent, modifier: Modifier) {
    val screen = LocalBigScreen.current
    BigButton(
        text = stringResource(CoreCommonR.string.player_shuffle_play),
        icon = Icons.Rounded.Shuffle,
        focusKey = "shuffle",
        enabled = content.songs.isNotEmpty(),
        modifier = modifier,
        onClick = {
            PlayerManager.setShuffle(true)
            screen.playCollection(collection, content, content.songs.indices.random(), askForPart = false)
        }
    )
}

/** 歌单名和按钮要占多高就占多高，剩下的都给封面，按钮不会顶到屏幕底边 */
@Composable
private fun BigCollectionHero(collection: BigCollection, content: BigCollectionContent, modifier: Modifier) {
    val cover = content.coverUrl ?: collection.coverUrl
    Column(modifier.fillMaxHeight().padding(bottom = HeroBottom).focusGroup()) {
        BigCover(cover, HeroWidth, Modifier.weight(1f, fill = false).aspectRatio(1f), shape = BigMetrics.cardShape)
        Text(
            text = content.title ?: collection.title,
            style = BigText.section,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 12.dp).semantics { heading() }
        )
        BigLine(
            text = songCountText(content),
            style = BigText.label, alpha = 0.7f, modifier = Modifier.padding(top = 2.dp)
        )
        // 歌曲还没到时先占好位置，封面不会忽大忽小
        if (content.songs.isNotEmpty() || content.loading) {
            Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BigCollectionPlay(collection, content, Modifier.fillMaxWidth())
                BigCollectionShuffle(collection, content, Modifier.fillMaxWidth())
            }
        }
    }
}

/** 整单播放时不逐个问分段，点中某一首时才问 */
internal fun BigEnvironment.playCollection(
    collection: BigCollection,
    content: BigCollectionContent,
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
private fun BigCollectionSongs(collection: BigCollection, content: BigCollectionContent, more: BigMore) {
    val screen = LocalBigScreen.current
    val state = rememberLazyListState()
    val playing by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val playingKey = remember(playing) { playing?.stableKey() }
    val downloads by GlobalDownloadManager.downloadPresenceVersion.collectAsStateWithLifecycle()
    val songKeys = remember(content.songs) { uniqueSongKeys(content.songs) }
    val count = content.songs.size
    val paging = rememberBigPaging(collection.key, count, more, state::nearEnd)
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().focusRestorer(),
        contentPadding = PaddingValues(start = 6.dp, end = BigMetrics.edge, top = 6.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        itemsIndexed(content.songs, key = { index, _ -> songKeys[index] }) { index, song ->
            BigSongRow(
                song = song,
                coverUrl = rememberOnlineSongRowCoverUrl(song, downloads),
                index = index + 1,
                playing = playingKey != null && song.stableKey() == playingKey,
                modifier = with(paging) { Modifier.landing(index) },
                focusKey = songKeys[index],
                onClick = { screen.playCollection(collection, content, index, askForPart = true) },
                onLongClick = { screen.showSongMenu(song) }
            )
        }
        if (paging.stalled && more.available) item(key = "retry_more") { BigRetryMore(paging, count, more) }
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
