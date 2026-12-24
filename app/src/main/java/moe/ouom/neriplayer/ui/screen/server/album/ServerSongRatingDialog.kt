package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.subsonicErrorMessageRes
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicLibraryEditor
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 服务器上的评分；[rating] 为空表示还没读到，读到之前不能改，免得覆盖原来的分数 */
internal class ServerSongRatingState(private val ref: ServerSongRef, private val editor: SubsonicLibraryEditor) {
    var rating by mutableStateOf<Int?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set

    suspend fun load() {
        error = null
        try {
            rating = editor.rating(ref)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            NPLogger.w("ServerSongRating", "Load rating failed: profile=${ref.profileId}", failure)
            error = subsonicErrorMessageRes(failure)
        }
    }

    fun save(scope: CoroutineScope, value: Int) {
        if (rating == null || saving) return
        saving = true
        error = null
        scope.launchLocalPlaylistMutation(operation = "setServerRating", onResult = { result ->
            saving = false
            result.onSuccess { rating = value }.onFailure { error = subsonicErrorMessageRes(it) }
        }) { editor.setRating(ref, value) }
    }
}

@Composable
internal fun ServerSongRatingDialog(song: SongItem, onDismiss: () -> Unit) {
    val ref = remember(song) { ServerSongRef.from(song) } ?: return
    val state = remember(ref) { ServerSongRatingState(ref, AppContainer.subsonicRepository.editor) }
    LaunchedEffect(state) { state.load() }
    val scope = rememberCoroutineScope()
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(song.displayName()) },
        text = { ServerSongRatingContent(state.rating, state.saving, state.error) { state.save(scope, it) } },
        dismissButton = {
            MiuixSettingsTextButton(onClick = { state.save(scope, 0) }, enabled = (state.rating ?: 0) > 0 && !state.saving) {
                Text(stringResource(CoreCommonR.string.server_rating_clear))
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_done)) }
        }
    )
}

@Composable
internal fun ServerSongRatingContent(rating: Int?, saving: Boolean, error: Int?, onRate: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            for (star in 1..SubsonicLibraryEditor.MAX_RATING) {
                val filled = star <= (rating ?: 0)
                HapticIconButton(onClick = { onRate(star) }, enabled = rating != null && !saving) {
                    Icon(
                        if (filled) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        stringResource(CoreCommonR.string.server_rating_value, star),
                        tint = if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if ((rating == null && error == null) || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            stringResource(error ?: CoreCommonR.string.server_rating_desc),
            style = MaterialTheme.typography.bodySmall,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
