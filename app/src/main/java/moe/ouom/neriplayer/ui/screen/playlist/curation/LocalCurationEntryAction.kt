package moe.ouom.neriplayer.ui.screen.playlist.curation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.R as AppR

/** 歌手页和热播榜只保留本地文件的词图管理 */
@Composable
internal fun LocalFilesCurationEntry(songs: List<SongItem>, tint: Color = Color.Unspecified) {
    val files = remember(songs) { songs.filter { it.isLocalSong() } }
    if (files.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    LocalCurationEntryAction(onClick = { open = true }, tint = tint)
    if (open) LocalCurationSheet(files, onDismissRequest = { open = false })
}

/** 顶栏入口；后台会话进行中时叠加进度环，提示用户可以回来查看 */
@Composable
internal fun LocalCurationEntryAction(
    onClick: () -> Unit,
    title: String = stringResource(AppR.string.local_curation_title),
    otherWorkRunning: Boolean = false,
    tint: Color = Color.Unspecified,
    coordinator: LocalCurationCoordinator = LocalCurationRuntime.coordinator
) {
    val session by coordinator.session.collectAsStateWithLifecycle()
    val running = otherWorkRunning || session?.stage == LocalCurationStage.ANALYZING ||
        session?.stage == LocalCurationStage.APPLYING
    HapticIconButton(onClick = onClick) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = title,
                tint = tint.takeOrElse { LocalContentColor.current }
            )
            AnimatedVisibility(
                visible = running,
                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                exit = fadeOut() + scaleOut(targetScale = 0.8f)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(34.dp),
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current.copy(alpha = 0.7f)
                )
            }
        }
    }
}
