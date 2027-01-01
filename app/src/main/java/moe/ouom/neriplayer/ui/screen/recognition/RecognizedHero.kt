package moe.ouom.neriplayer.ui.screen.recognition

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.ui.component.song.songTitleText
import moe.ouom.neriplayer.platform.recognition.RecognizedSong
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.playlist.importer.ImportPagePadding
import moe.ouom.neriplayer.ui.screen.tab.explore.SongRowMoreButton
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val ActionHeight = 52.dp

/** 封面下面的内容：把握最大的那一首放大来说，其余的排在后面 */
@Composable
internal fun RecognizedSongs(songs: List<RecognizedSong>, songActions: RecognizedSongActions, modifier: Modifier = Modifier) {
    val arrival = rememberArrival()
    val best = songs.first()
    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HeroTitle(best, Modifier.arriving(0, arrival))
        MatchMarks(best, Modifier.padding(top = 12.dp).arriving(1, arrival))
        HeroActions(best, songActions, Modifier.padding(top = 20.dp).arriving(2, arrival))
        if (songs.size > 1) {
            Text(
                text = stringResource(R.string.song_recognition_others),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = ImportPagePadding, end = ImportPagePadding, top = 28.dp, bottom = 6.dp)
                    .arriving(3, arrival)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        songs.drop(1).forEachIndexed { index, result ->
            key(result.key) { RecognizedSongRow(result, songActions, Modifier.arriving(4 + index, arrival)) }
        }
    }
}

@Composable
private fun HeroTitle(result: RecognizedSong, modifier: Modifier) {
    val context = LocalContext.current
    val song = result.song
    Column(
        // 听的时候眼睛多半不在屏幕上，认出来了要念出来
        modifier = modifier
            .widthIn(max = 420.dp)
            .padding(horizontal = 28.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = songTitleText(song, MaterialTheme.colorScheme.onSurface),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = listOf(song.displayArtist(), song.displayAlbum(context)).filter(String::isNotBlank).joinToString(" · "),
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HeroActions(result: RecognizedSong, songActions: RecognizedSongActions, modifier: Modifier) {
    val actions = remember(result, songActions) { songActions.forSong(result.song) }
    val favorite = songActions.isFavorite(result.song)
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        FavoriteToggle(favorite, enabled = songActions.favoritesReady, onToggle = actions.onToggleFavorite)
        HapticButton(
            onClick = actions.onClick,
            // 小窗里放不下时让它变窄，两边的圆钮不能被挤掉
            modifier = Modifier.weight(1f, fill = false).height(ActionHeight).widthIn(min = 168.dp),
            contentPadding = PaddingValues(start = 22.dp, end = 28.dp)
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(CoreCommonR.string.player_play),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
        SongRowMoreButton(songActions.rowState(result.song), actions, Modifier.roundSideAction())
    }
}

@Composable
private fun FavoriteToggle(favorite: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    HapticIconButton(
        onClick = onToggle,
        enabled = enabled,
        modifier = Modifier.roundSideAction().alpha(if (enabled) 1f else 0.5f)
    ) {
        AnimatedContent(
            targetState = favorite,
            transitionSpec = {
                (fadeIn(tween(120)) + scaleIn(NeriMotion.bouncy(), initialScale = 0.4f)) togetherWith
                    (fadeOut(tween(90)) + scaleOut(tween(120), targetScale = 0.6f))
            },
            label = "song-recognition-favorite"
        ) { on ->
            Icon(
                imageVector = if (on) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = stringResource(
                    if (on) CoreCommonR.string.action_unfavorite else CoreCommonR.string.nowplaying_favorite
                ),
                tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 主按钮两边的小圆钮，比主按钮安静一级 */
@Composable
private fun Modifier.roundSideAction(): Modifier =
    clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)).size(ActionHeight)
