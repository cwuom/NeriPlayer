package moe.ouom.neriplayer.ui.screen.nowplaying.actions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import moe.ouom.neriplayer.ui.component.control.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import moe.ouom.neriplayer.ui.component.overlay.DialogActionTextButton
import androidx.compose.runtime.Composable
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.core.di.AppContainer
import kotlinx.coroutines.flow.map
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.DISLIKE_ARTIST_ID_PREFIX
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.dislikeArtistKey
import moe.ouom.neriplayer.data.model.heartbeat.DislikeDisplay
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn

/** 标记时一并记下歌名、歌手和封面：名单页离线也能显示，不必再去网易云查。 */
internal fun SongItem.dislikeDisplay(): DislikeDisplay = DislikeDisplay(
    title = (customName ?: name).trim().takeIf { it.isNotEmpty() },
    subtitle = (customArtist ?: artist).trim().takeIf { it.isNotEmpty() },
    coverUrl = (customCoverUrl ?: coverUrl)?.takeIf { it.isNotBlank() },
)

/**
 * 一首歌里可以单独拉黑的一位歌手。
 *
 * [keys] 是心动选歌时会拿来匹配这位歌手的全部键，第一个是新标记写入的键（有网易云 id 时按 id）。
 * 其余是旧数据可能用过的键：按名字、按整串歌手名；只要命中其中一个，播放时就已经在屏蔽。
 */
internal data class DislikeArtistChoice(val name: String, val keys: List<String>) {
    val key: String get() = keys.first()

    fun isMarked(artistKeys: Set<String>): Boolean = keys.any { it in artistKeys }
}

/**
 * 拆出这首歌的每一位歌手，键的口径与 [SongItem.dislikeArtistKeys] 一致。
 *
 * 恢复的队列里网易云的歌只剩歌手名，播放时会拿 [marked] 里按编号记的条目按名字对。这里也要认出来，不然显示成没标记，也取消不掉。
 */
internal fun SongItem.dislikeArtistChoices(marked: List<DislikeEntry> = emptyList()): List<DislikeArtistChoice> {
    val numbered = if (neteaseArtists.isNullOrEmpty() && isNeteaseSource()) {
        marked.filter { it.key.startsWith(DISLIKE_ARTIST_ID_PREFIX) && !it.title.isNullOrBlank() }
            .groupBy({ dislikeArtistKey(0L, it.title.orEmpty()) }, { it.key })
    } else {
        emptyMap()
    }
    // 旧版本按整串歌手名建的键：命中时每一位都算已标记，取消任意一位都会删掉它
    val joinedKey = artistIdentityKey().takeIf { it.isNotBlank() }
    val artists = neteaseArtists.orEmpty()
        .filter { it.name.isNotBlank() }
        .map { it.id to it.name.trim() }
        .ifEmpty {
            // AC/DC 这样的名字自己有斜杠，标记过的就不再拆开
            artist.split(" / ").flatMap { if (dislikeArtistKey(0L, it) in numbered) listOf(it) else it.split('/') }
                .map { it.trim() }.filter { it.isNotEmpty() }.map { 0L to it }
        }
    return artists
        .map { (id, name) ->
            DislikeArtistChoice(
                name = name,
                keys = (listOfNotNull(dislikeArtistKey(id, name), dislikeArtistKey(0L, name), joinedKey) +
                    numbered[dislikeArtistKey(0L, name)].orEmpty()).distinct(),
            )
        }
        .distinctBy { it.key }
}

/** 名单里的歌手条目，歌曲条目不混进来。 */
@Composable
internal fun rememberDislikedArtists(): State<List<DislikeEntry>> {
    val flow = remember {
        AppContainer.dislikedSongRepo.entriesFlow.map { entries -> entries.filter { it.kind == DislikeKind.ARTIST } }
    }
    return flow.collectAsStateWithLifecycle(initialValue = emptyList())
}

/**
 * 已标记就删掉所有命中的键，连旧键一起，否则播放时仍会被旧键拦下；
 * 未标记时按新键标记一条。
 */
internal suspend fun toggleArtistDislike(choice: DislikeArtistChoice, artistKeys: Set<String>) {
    val repository = AppContainer.dislikedSongRepo
    val marked = choice.keys.filter { it in artistKeys }
    if (marked.isEmpty()) {
        repository.toggle(choice.key, DislikeKind.ARTIST, DislikeDisplay(title = choice.name))
    } else {
        repository.removeRefs(marked.map { it to DislikeKind.ARTIST })
    }
}

/** 合唱曲有多位歌手时让用户挑：只拉黑其中一位，不能连带另一位的全部作品。 */
@Composable
internal fun DislikeArtistPickerDialog(
    choices: List<DislikeArtistChoice>,
    artistKeys: Set<String>,
    onToggle: (DislikeArtistChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    DensityScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.heartbeat_dislike_artist_picker_title)) },
        text = {
            ScrollableDialogColumn {
                Text(
                    text = stringResource(R.string.heartbeat_dislike_artist_picker_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                choices.forEach { choice ->
                    ArtistChoiceRow(choice, checked = choice.isMarked(artistKeys), onToggle = { onToggle(choice) })
                }
            }
        },
        confirmButton = {
            DialogActionTextButton(onClick = onDismiss) { Text(stringResource(R.string.heartbeat_dislike_artist_picker_done)) }
        },
    )
}

@Composable
private fun ArtistChoiceRow(choice: DislikeArtistChoice, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Spacer(Modifier.width(4.dp))
        Text(
            text = choice.name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
