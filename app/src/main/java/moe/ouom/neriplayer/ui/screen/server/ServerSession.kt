package moe.ouom.neriplayer.ui.screen.server

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.playback.start.continuePlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.subsonicErrorMessageRes
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerPlayQueue
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicSession
import moe.ouom.neriplayer.platform.subsonic.repository.isServerShareDisabled
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenu
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable
import moe.ouom.neriplayer.ui.haptic.HapticIconButton

/** 本机播放器里正在用的队列 */
internal data class LocalPlayQueue(val songs: List<SongItem>, val currentIndex: Int, val positionMs: Long)

internal interface ServerSessionPlayer {
    fun queue(): LocalPlayQueue
    fun play(queue: ServerPlayQueue)
}

/** 在两台设备之间接着听、分享链接、让服务器扫描；结果都用底部提示告诉用户 */
internal class ServerSessionActions(
    private val scope: CoroutineScope,
    private val resources: Resources,
    private val session: SubsonicSession,
    private val player: ServerSessionPlayer,
    private val pending: PendingServerPlayback,
    private val shareLink: (String) -> Unit,
    private val showMessage: suspend (String) -> Unit
) {
    fun continueQueue(profileId: String) = pending.start {
        report("continueServerQueue") {
            val queue = session.playQueue(profileId)
            queue?.let(player::play)
            if (queue == null) resources.getString(CoreCommonR.string.server_queue_empty) else null
        }
    }

    fun saveQueue(profileId: String) {
        // 存的是点按钮那一刻的队列，等前一次保存的时候播放器可能已经往后走了
        val queue = player.queue()
        run("saveServerQueue") {
            // 点过之后离开页面也要存完
            val saved = withContext(NonCancellable) {
                session.savePlayQueue(profileId, queue.songs, queue.currentIndex, queue.positionMs)
            }
            if (saved == 0) resources.getString(CoreCommonR.string.server_queue_nothing)
            else resources.getString(CoreCommonR.string.server_queue_saved, saved)
        }
    }

    fun scan(profileId: String) = run("startServerScan") {
        session.startScan(profileId)
        resources.getString(CoreCommonR.string.server_scan_started)
    }

    fun share(song: SongItem) {
        ServerSongRef.from(song)?.let { ref -> share { session.share(ref) } }
    }

    fun share(collection: ServerAlbum) = share { session.share(collection) }

    private fun share(link: suspend () -> String) = run("shareFromServer") {
        shareLink(link())
        null
    }

    private fun run(operation: String, action: suspend () -> String?) {
        scope.launch { report(operation, action) }
    }

    private suspend fun report(operation: String, action: suspend () -> String?) {
        val message = try { action() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            NPLogger.w("ServerSession", "$operation failed", error)
            resources.getString(
                if (operation == "shareFromServer" && isServerShareDisabled(error)) CoreCommonR.string.server_share_disabled
                else subsonicErrorMessageRes(error)
            )
        }
        message?.let { scope.launch { showMessage(it) } }
    }
}

private object AppServerSessionPlayer : ServerSessionPlayer {
    override fun queue(): LocalPlayQueue {
        val queue = PlayerManager.currentQueueDisplaySnapshot()
        return LocalPlayQueue(queue.items.map { it.song }, queue.currentDisplayIndex.coerceAtLeast(0),
            PlayerManager.playbackPositionFlow.value)
    }

    override fun play(queue: ServerPlayQueue) =
        continuePlaylist(queue.songs, queue.currentIndex, queue.positionMs)
}

private fun Context.shareServerLink(url: String) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    startActivityOrShowUnavailable(Intent.createChooser(intent, null))
}

@Composable
internal fun rememberServerSession(snackbar: SnackbarHostState): ServerSessionActions {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    return remember(scope, context, resources, snackbar) {
        ServerSessionActions(scope, resources, AppContainer.subsonicRepository.session, AppServerSessionPlayer,
            PendingServerPlayback.shared, shareLink = context::shareServerLink) { snackbar.showNeriSnackbar(it) }
    }
}

@Composable
internal fun ServerSessionMenu(profileId: String, actions: ServerSessionActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        HapticIconButton(onClick = { expanded = true }) {
            Icon(Icons.Filled.MoreVert, stringResource(CoreCommonR.string.cd_more_actions))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(CoreCommonR.string.server_queue_continue)) },
                leadingIcon = { Icon(Icons.Outlined.CloudDownload, null) },
                onClick = { expanded = false; actions.continueQueue(profileId) }
            )
            DropdownMenuItem(
                text = { Text(stringResource(CoreCommonR.string.server_queue_save)) },
                leadingIcon = { Icon(Icons.Outlined.CloudUpload, null) },
                onClick = { expanded = false; actions.saveQueue(profileId) }
            )
            DropdownMenuItem(
                text = { Text(stringResource(CoreCommonR.string.server_scan_start)) },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                onClick = { expanded = false; actions.scan(profileId) }
            )
        }
    }
}

@Composable
internal fun ServerShareMenuItem(onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(stringResource(CoreCommonR.string.server_share_link)) },
    leadingIcon = { Icon(Icons.Outlined.Share, null) },
    onClick = onClick
)
