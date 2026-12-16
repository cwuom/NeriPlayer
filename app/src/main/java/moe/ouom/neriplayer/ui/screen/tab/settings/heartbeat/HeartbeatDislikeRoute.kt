package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.heartbeat.DislikeDisplay
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import org.json.JSONObject

/**
 * 管理页的界面状态：ViewModel 管数据，这里管「当前开着哪个面板、是不是在多选」。
 *
 * 放在设置页这一层持有，而不是某个 lazy item 里：列表滚动时 item 会被回收，
 * 面板和多选状态跟着 item 走就会在滚动中凭空消失。
 */
@Stable
internal class HeartbeatDislikePageState(val viewModel: HeartbeatDislikeViewModel) {
    var ui by mutableStateOf(HeartbeatDislikeUiState())
    var selectionMode by mutableStateOf(false)
    var detail by mutableStateOf<DislikeListItem?>(null)
    var editingDefault by mutableStateOf(false)
    var batchEditing by mutableStateOf(false)
    var confirmingRemove by mutableStateOf(false)

    fun exitSelection() {
        selectionMode = false
        viewModel.clearSelection()
    }

    fun reset() {
        exitSelection()
        detail = null
        editingDefault = false
        batchEditing = false
        confirmingRemove = false
    }
}

/**
 * 只有页面处于激活状态时才订阅数据：设置首页和其他子页不需要为这份名单解码 JSON。
 */
@Composable
internal fun rememberHeartbeatDislikePageState(activePage: SettingsPage?): HeartbeatDislikePageState {
    val viewModel: HeartbeatDislikeViewModel = viewModel {
        HeartbeatDislikeViewModel(
            repository = AppContainer.dislikedSongRepo,
            metadataLoader = ::loadNeteaseSongDisplays,
        )
    }
    val state = remember(viewModel) { HeartbeatDislikePageState(viewModel) }
    if (activePage == SettingsPage.HeartbeatDislike) {
        // 切换主标签时设置页可能直接退出组合，不能把旧选择留给下一次批量操作
        DisposableEffect(state) {
            onDispose {
                state.reset()
                viewModel.onPageHidden()
            }
        }
        LaunchedEffect(state) {
            launch { viewModel.onPageShown() }
            viewModel.uiState.collect { state.ui = it }
        }
    }
    return state
}

internal fun heartbeatDetailPageItems(
    state: HeartbeatDislikePageState,
): Map<SettingsPage, LazyListScope.() -> Unit> = mapOf(
    SettingsPage.HeartbeatDislike to { heartbeatDislikePageItems(state) },
)

/**
 * 按歌曲 id 批量取歌名、歌手和封面。
 *
 * 走网易云的歌曲详情接口，未登录也能用；接口失败或返回异常时给空表，
 * 由 ViewModel 决定是否继续下一批。
 */
private suspend fun loadNeteaseSongDisplays(ids: List<Long>): Map<Long, DislikeDisplay> =
    withContext(Dispatchers.IO) {
        val raw = runCatching { AppContainer.neteaseClient.getSongDetailCancellable(ids) }
            .logFallback("HeartbeatDislike") { "Load disliked song info failed: songs=${ids.size}" }
            .getOrNull()
            ?: return@withContext emptyMap()
        runCatching { parseSongDisplays(raw) }
            .logFallback("HeartbeatDislike") { "Parse disliked song info failed: songs=${ids.size}" }
            .getOrDefault(emptyMap())
    }

internal fun parseSongDisplays(raw: String): Map<Long, DislikeDisplay> {
    val root = JSONObject(raw)
    if (root.optInt("code", -1) != 200) return emptyMap()
    val songs = root.optJSONArray("songs") ?: return emptyMap()
    val result = HashMap<Long, DislikeDisplay>(songs.length())
    for (index in 0 until songs.length()) {
        val song = songs.optJSONObject(index) ?: continue
        val id = song.optLong("id", 0L)
        val name = song.optString("name").trim()
        if (id <= 0L || name.isEmpty()) continue
        val artists = song.optJSONArray("ar")
        val artistNames = (0 until (artists?.length() ?: 0))
            .mapNotNull { artists?.optJSONObject(it)?.optString("name")?.trim()?.takeIf(String::isNotEmpty) }
        result[id] = DislikeDisplay(
            title = name,
            subtitle = artistNames.joinToString(" / ").takeIf { it.isNotEmpty() },
            coverUrl = song.optJSONObject("al")?.optString("picUrl")
                ?.replaceFirst("http://", "https://")
                ?.takeIf { it.isNotBlank() },
        )
    }
    return result
}
