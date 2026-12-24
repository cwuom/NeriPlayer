package moe.ouom.neriplayer.ui.screen.server.playlist

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem
import moe.ouom.neriplayer.ui.haptic.HapticIconButton

/** 专辑或歌手在服务器上的收藏状态；没读到之前不能点，避免把已收藏的再收藏一次 */
internal class ServerStarState(
    private val read: suspend () -> Boolean,
    private val write: (starred: Boolean, onResult: (saved: Boolean) -> Unit) -> Unit
) {
    var starred by mutableStateOf<Boolean?>(null)
        private set
    private var writing by mutableStateOf(false)
    /** 写完一次才能再点，否则较早的请求可能最后才到服务器 */
    val canToggle: Boolean get() = starred != null && !writing

    private var toggles = 0

    /** 页面刷新时也重读：写入超时的时候，服务器可能已经改好了。读的过程中又点过，就以点击为准 */
    suspend fun load() {
        val before = toggles
        try { read().let { if (toggles == before) starred = it } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { NPLogger.w("ServerStar", "Read star state failed", error) }
    }

    fun toggle() {
        val target = !(starred ?: return)
        if (writing) return
        toggles++
        writing = true
        write(target) { saved ->
            writing = false
            if (saved) { toggles++; starred = target }
        }
    }
}

/** 页面每次加载完（[loading] 变化时）都会重读 */
@Composable
internal fun rememberServerStarState(
    key: String,
    loading: Boolean = false,
    read: suspend () -> Boolean,
    write: (starred: Boolean, onResult: (saved: Boolean) -> Unit) -> Unit
): ServerStarState {
    val state = remember(key) { ServerStarState(read, write) }
    LaunchedEffect(state, loading) { if (!loading) state.load() }
    return state
}

@Composable
internal fun ServerStarMenuItem(state: ServerStarState, onClose: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(serverStarLabel(state))) },
        leadingIcon = { ServerStarIcon(state, null) },
        enabled = state.canToggle,
        onClick = { onClose(); state.toggle() }
    )
}

@Composable
internal fun ServerStarButton(state: ServerStarState) {
    HapticIconButton(onClick = state::toggle, enabled = state.canToggle) {
        ServerStarIcon(state, stringResource(serverStarLabel(state)))
    }
}

@Composable
private fun ServerStarIcon(state: ServerStarState, description: String?) =
    Icon(if (state.starred == true) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, description)

private fun serverStarLabel(state: ServerStarState): Int =
    if (state.starred == true) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add
