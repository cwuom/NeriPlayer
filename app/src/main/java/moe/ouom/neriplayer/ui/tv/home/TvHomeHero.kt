package moe.ouom.neriplayer.ui.tv.home

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigCover
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.component.bigScrollSection
import moe.ouom.neriplayer.ui.bigscreen.home.rememberBigQuickPlay
import moe.ouom.neriplayer.ui.bigscreen.library.BigScanButton
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen

private val HeroHeight = 184.dp
private val HeroCover = 168.dp

/**
 * 首页最上面的一大块
 *
 * 打开应用焦点就停在播放按钮上，按一下就有声音。放过歌的接着放，没放过的给随机播放，
 * 什么歌都没有时告诉用户从哪里开始
 */
@Composable
internal fun TvHomeHero(song: SongItem?, coverUrl: String?) = Row(
    modifier = Modifier.fillMaxWidth().bigScrollSection().heightIn(min = HeroHeight).padding(start = BigMetrics.edge, end = BigMetrics.edge, bottom = 12.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.weight(1f).focusGroup()) {
            if (song != null) TvHeroPlaying(song) else TvHeroStart()
        }
    }
    if (song != null) BigCover(coverUrl, HeroCover, Modifier.padding(start = 40.dp).size(HeroCover), shape = RoundedCornerShape(20.dp))
}

@Composable
private fun TvHeroPlaying(song: SongItem) {
    val screen = LocalBigScreen.current
    val playing by PlayerManager.playbackControlPlayingFlow.collectAsStateWithLifecycle()
    BigLine(
        stringResource(if (playing) AppR.string.tv_now_playing else CoreCommonR.string.player_continue),
        BigText.title.copy(color = MaterialTheme.colorScheme.primary)
    )
    TvHeroTitle(song.displayName(), song.subtitle)
    BigLine(song.displayArtist(), BigText.section, Modifier.padding(top = 2.dp), scrolling = true, alpha = 0.76f)
    TvHeroProgress(song, Modifier.padding(top = 12.dp, bottom = 14.dp))
    TvHeroButtons {
        BigButton(
            text = stringResource(if (playing) CoreCommonR.string.player_pause else CoreCommonR.string.player_play),
            icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            focusKey = "hero/play",
            onClick = { PlayerManager.togglePlayPause() }
        )
        BigButton(stringResource(CoreCommonR.string.player_next), { PlayerManager.next() }, icon = Icons.Rounded.SkipNext, focusKey = "hero/next")
        BigButton(stringResource(AppR.string.tv_open_player), screen.openPlayer, icon = Icons.Rounded.Lyrics, focusKey = "hero/player")
    }
}

@Composable
private fun TvHeroStart() {
    val screen = LocalBigScreen.current
    val quick = rememberBigQuickPlay()
    TvHeroTitle(stringResource(AppR.string.tv_start_title))
    BigLine(
        stringResource(if (quick != null) AppR.string.tv_start_ready else AppR.string.tv_start_empty),
        BigText.section, Modifier.padding(top = 4.dp, bottom = 22.dp), alpha = 0.76f
    )
    TvHeroButtons {
        if (quick != null) BigButton(
            stringResource(quick.labelRes), { screen.playShuffled(quick.songs) }, icon = Icons.Rounded.Shuffle, focusKey = "hero/shuffle"
        )
        BigButton(
            stringResource(BigSection.Search.labelRes), { screen.navigator.select(BigSection.Search) }, icon = BigSection.Search.icon, focusKey = "hero/search"
        )
        if (quick == null) {
            BigButton(
                stringResource(CoreCommonR.string.login_title), { screen.navigator.select(BigSection.Settings) },
                icon = Icons.Rounded.AccountCircle, focusKey = "hero/login"
            )
            BigScanButton("hero/scan")
        }
    }
}

/** 长歌名滚动显示，不换行，换首歌时下面的内容不会上下跳 */
@Composable
private fun TvHeroTitle(text: String, songSubtitle: String? = null) =
    BigLine(text, BigText.hero, Modifier.semantics { heading() }, scrolling = true, songSubtitle = songSubtitle)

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
