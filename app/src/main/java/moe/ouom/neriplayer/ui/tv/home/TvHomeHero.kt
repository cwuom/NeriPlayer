package moe.ouom.neriplayer.ui.tv.home

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.tv.component.TvButton
import moe.ouom.neriplayer.ui.tv.component.TvCover
import moe.ouom.neriplayer.ui.tv.component.TvLine
import moe.ouom.neriplayer.ui.tv.component.TvMetrics
import moe.ouom.neriplayer.ui.tv.component.TvText
import moe.ouom.neriplayer.ui.tv.component.tvScrollSection
import moe.ouom.neriplayer.ui.tv.library.TvScanButton
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvSection

private val HeroHeight = 184.dp
private val HeroCover = 170.dp

/**
 * 首页最上面的一大块
 *
 * 打开应用焦点就停在播放按钮上，按一下就有声音。放过歌的接着放，没放过的给随机播放，
 * 什么歌都没有时告诉用户从哪里开始
 */
@Composable
internal fun TvHomeHero(song: SongItem?, coverUrl: String?) = Row(
    modifier = Modifier.fillMaxWidth().tvScrollSection().height(HeroHeight).padding(horizontal = TvMetrics.edge),
    verticalAlignment = Alignment.CenterVertically
) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.weight(1f).fillMaxHeight().focusGroup(), verticalArrangement = Arrangement.Center) {
            if (song != null) TvHeroPlaying(song) else TvHeroStart()
        }
    }
    if (song != null) TvCover(coverUrl, HeroCover, Modifier.padding(start = 40.dp).size(HeroCover), shape = RoundedCornerShape(20.dp))
}

@Composable
private fun TvHeroPlaying(song: SongItem) {
    val tv = LocalTv.current
    val playing by PlayerManager.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    TvLine(
        stringResource(if (playing) AppR.string.tv_now_playing else CoreCommonR.string.player_continue),
        TvText.title.copy(color = MaterialTheme.colorScheme.primary)
    )
    TvHeroTitle(song.displayName())
    TvLine(song.displayArtist(), TvText.section, Modifier.padding(top = 2.dp), alpha = 0.76f)
    TvHeroProgress(song, Modifier.padding(top = 12.dp, bottom = 14.dp))
    TvHeroButtons {
        TvButton(
            text = stringResource(if (playing) CoreCommonR.string.player_pause else CoreCommonR.string.player_play),
            icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            focusKey = "hero/play",
            onClick = { PlayerManager.togglePlayPause() }
        )
        TvButton(stringResource(CoreCommonR.string.player_next), { PlayerManager.next() }, icon = Icons.Rounded.SkipNext, focusKey = "hero/next")
        TvButton(stringResource(AppR.string.tv_open_player), tv.openPlayer, icon = Icons.Rounded.Lyrics, focusKey = "hero/player")
    }
}

@Composable
private fun TvHeroStart() {
    val tv = LocalTv.current
    val quick = rememberTvQuickPlay()
    TvHeroTitle(stringResource(AppR.string.tv_start_title))
    TvLine(
        stringResource(if (quick != null) AppR.string.tv_start_ready else AppR.string.tv_start_empty),
        TvText.section, Modifier.padding(top = 4.dp, bottom = 22.dp), alpha = 0.76f
    )
    TvHeroButtons {
        if (quick != null) TvButton(
            stringResource(quick.labelRes), { tv.playShuffled(quick.songs) }, icon = Icons.Rounded.Shuffle, focusKey = "hero/shuffle"
        )
        TvButton(
            stringResource(TvSection.Search.labelRes), { tv.navigator.select(TvSection.Search) }, icon = TvSection.Search.icon, focusKey = "hero/search"
        )
        if (quick == null) {
            TvButton(
                stringResource(CoreCommonR.string.login_title), { tv.navigator.select(TvSection.Settings) },
                icon = Icons.Rounded.AccountCircle, focusKey = "hero/login"
            )
            TvScanButton("hero/scan")
        }
    }
}

/** 高度是固定的，长歌名滚动显示，不换行 */
@Composable
private fun TvHeroTitle(text: String) = TvLine(text, TvText.hero, Modifier.semantics { heading() }, scrolling = true)

/** 文字长的语言一行放不下时换行 */
@Composable
private fun TvHeroButtons(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }

@Composable
private fun TvHeroProgress(song: SongItem, modifier: Modifier) {
    val position = PlayerManager.playbackPositionFlow.collectAsStateWithLifecycle()
    val known by PlayerManager.playbackDurationFlow.collectAsStateWithLifecycle()
    val duration = known.takeIf { it > 0L } ?: song.durationMs
    val color = MaterialTheme.colorScheme.primary
    Box(
        modifier.widthIn(max = 420.dp).fillMaxWidth().height(4.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f), CircleShape)
            .drawBehind {
                val fraction = if (duration > 0L) (position.value.toFloat() / duration).coerceIn(0f, 1f) else 0f
                drawRoundRect(color, size = Size(size.width * fraction, size.height), cornerRadius = CornerRadius(size.height / 2))
            }
    )
}

/** 一按就能随机播放的一批歌 */
internal class TvQuickPlay(@param:StringRes val labelRes: Int, val songs: List<SongItem>)

/** 有喜欢的歌就放喜欢的，没有就放本机的 */
@Composable
internal fun rememberTvQuickPlay(): TvQuickPlay? {
    val context = LocalContext.current
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repo.playlists.collectAsStateWithLifecycle()
    val library by AppContainer.localLibraryRepo.snapshot.collectAsStateWithLifecycle()
    return remember(playlists, library, context) {
        val favorites = FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty()
        tvQuickPlay(favorites, local = library?.albums.orEmpty().flatMap { it.songs })
    }
}

internal fun tvQuickPlay(favorites: List<SongItem>, local: List<SongItem>): TvQuickPlay? = when {
    favorites.isNotEmpty() -> TvQuickPlay(AppR.string.tv_shuffle_favorites, favorites)
    local.isNotEmpty() -> TvQuickPlay(AppR.string.tv_shuffle_local, local)
    else -> null
}
