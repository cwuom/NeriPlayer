package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistsCreatedResult
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 要存成本地歌单的一组歌 */
internal class NamedSongs(val name: String, val songs: List<SongItem>)

/** 把自动歌单存成本地歌单。没有 [snackbar] 的页面用应用的提示条 */
@Stable
internal class RoamingMixSaver(
    private val context: Context,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState?,
    private val repositoryOf: () -> LocalPlaylistRepository = { LocalPlaylistRepository.getInstance(context) }
) {
    /** 存完之前不能再存一次 */
    var saving by mutableStateOf(false)
        private set

    fun save(mixes: List<NamedSongs>, onSaved: () -> Unit = {}) {
        if (saving || mixes.isEmpty()) return
        saving = true
        val repository = repositoryOf()
        scope.launchLocalPlaylistMutation(
            operation = "createPlaylistsFromRoamingMixes",
            onResult = { result ->
                saving = false
                if (result.isSuccess) onSaved()
                scope.showPlaylistsCreatedResult(context, snackbar, repository, result)
            }
        ) { createAll(repository, mixes) }
    }

    /** 要么全部存下，要么一个都不留，不然提示失败了却多出几个歌单 */
    private suspend fun createAll(repository: LocalPlaylistRepository, mixes: List<NamedSongs>): List<LocalPlaylist> {
        val created = ArrayList<LocalPlaylist>(mixes.size)
        var complete = false
        try {
            for (mix in mixes) created += repository.createPlaylistWithSongs(mix.name, mix.songs)
            complete = true
        } finally {
            if (!complete) created.forEach { repository.undoCreatedPlaylist(it) }
        }
        return created
    }
}

@Composable
internal fun rememberRoamingMixSaver(snackbar: SnackbarHostState? = null): RoamingMixSaver {
    val context = LocalContext.current
    val scope = rememberStorageSafeScope()
    return remember(context, scope, snackbar) { RoamingMixSaver(context, scope, snackbar) }
}
