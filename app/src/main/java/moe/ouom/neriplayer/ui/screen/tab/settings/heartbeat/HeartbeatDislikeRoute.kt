package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage

/**
 * 二级页的装配入口。
 *
 * 为什么单独一层 [HeartbeatDislikeRoute] 而不是在 `SettingsScreen` 里直接
 * `viewModel { ... }`：设置页那个 when 已经很长，把构造细节留在这里，
 * 设置页只多一行调用，后续改依赖不会再去碰作者的巨型文件。
 */
@Composable
internal fun HeartbeatDislikeRoute(modifier: Modifier = Modifier) {
    val kindStrings = DislikeKindStrings(
        song = stringResource(R.string.heartbeat_dislike_kind_song),
        artist = stringResource(R.string.heartbeat_dislike_kind_artist),
    )
    // 每次重组都新建工厂对象本身无害，但它被当成 viewModel 的构造参数时
    // 会参与 remembered 的键，故用 remember 固定下来，避免无谓重建 ViewModel。
    // 元信息缓存跨重组存活：工厂本身会被 remember 重建，缓存不能跟着丢
    val metadataCache = remember { DislikeMetadataCache() }
    val itemFactory = remember(kindStrings, metadataCache) {
        CachedDislikeItemFactory(metadataCache, kindStrings)
    }
    val viewModel: HeartbeatDislikeViewModel = viewModel {
        HeartbeatDislikeViewModel(
            repository = AppContainer.dislikedSongRepo,
            itemFactory = itemFactory,
            metadataLoader = { ids -> loadDislikeMetadata(ids, metadataCache) },
        )
    }
    // ViewModel.init 只在首次创建时跑一次；进程存活期间再次进入本页时补一次清理。
    LaunchedEffect(viewModel) {
        viewModel.purgeExpired()
    }
    HeartbeatDislikePage(viewModel = viewModel, modifier = modifier)
}

/**
 * 「不喜欢名单」二级页的列表内容，作为数据项并入设置页分发表。
 *
 * 仿照 [moe.ouom.neriplayer.ui.screen.tab.settings.component.floating.floatingLyricsDetailPageItems]
 * 的做法：页面内容定义在 SettingsScreen 之外，返回 Map 参与既有 `+` 链，
 * `SettingsScreen` 内不为本功能增加任何函数体行数。
 */
internal fun heartbeatDetailPageItems(): Map<SettingsPage, LazyListScope.() -> Unit> = mapOf(
    SettingsPage.HeartbeatDislike to {
        item(key = "${SettingsPage.HeartbeatDislike.name}:content") {
            HeartbeatDislikeRoute()
        }
    },
)

/**
 * 「不喜欢名单」二级页在设置页分发表里的挂载项。
 *
 * 为什么是 LazyListScope 扩展而不是在 `SettingsScreen` 的分支里写 `item { }`：
 * `SettingsScreen` 是作者维护的巨型函数，已被行数棘轮顶在基线上，
 * 任何净增都会让它超标。仓库里 `settingsStorageProcessingItem`、
 * `settingsBackupPageItems` 都是同一套做法——分发处一行调用，实现在自有文件里。
 */
internal fun LazyListScope.settingsHeartbeatDislikePageItem(selectedPage: SettingsPage) {
    item(key = "${selectedPage.name}:content") {
        HeartbeatDislikeRoute()
    }
}

/**
 * 批量拉取歌曲元信息并写入缓存。
 *
 * 只请求缓存里缺失的 id：网易云批量详情一次可带多条，重复请求没有意义。
 * 任何异常都折算成空结果——列表会回退成身份键展示，不该因为网络问题让页面不可用。
 *
 * 为什么自己解析 JSON 而不用 `parseNeteaseSongDetail`：那个函数只取 `songs[0]`，
 * 批量请求会丢掉除第一首外的全部结果；按 id 从 `songs[]` 里精确匹配才能一次拿全。
 */
private suspend fun loadDislikeMetadata(
    ids: Set<Long>,
    cache: DislikeMetadataCache,
): Map<Long, CachedDislikeMetadata> = withContext(Dispatchers.IO) {
    val missing = ids.filter { cache.get(it) == null }
    if (missing.isEmpty()) return@withContext emptyMap()
    val result = mutableMapOf<Long, CachedDislikeMetadata>()
    missing.chunked(METADATA_BATCH_SIZE).forEach { batch ->
        val raw = runCatching {
            AppContainer.neteaseClient.getSongDetailCancellable(batch)
        }.getOrNull() ?: return@forEach
        runCatching {
            val root = JSONObject(raw)
            if (root.optInt("code", -1) != 200) return@runCatching
            val songs = root.optJSONArray("songs") ?: return@runCatching
            for (index in 0 until songs.length()) {
                val song = songs.optJSONObject(index) ?: continue
                val id = song.optLong("id", 0L)
                if (id <= 0L) continue
                val name = song.optString("name").orEmpty()
                if (name.isBlank()) continue
                val artists = song.optJSONArray("ar")
                val artist = buildString {
                    if (artists != null) {
                        for (i in 0 until artists.length()) {
                            val item = artists.optJSONObject(i) ?: continue
                            val artistName = item.optString("name").orEmpty()
                            if (artistName.isBlank()) continue
                            if (isNotEmpty()) append(" / ")
                            append(artistName)
                        }
                    }
                }
                val album = song.optJSONObject("al")
                result[id] = CachedDislikeMetadata(
                    name = name,
                    artist = artist,
                    coverUrl = album?.optString("picUrl")?.takeIf { it.isNotBlank() },
                )
            }
        }
    }
    cache.putAll(result)
    result
}

/** 网易云批量详情接口单次建议条数，过大会被服务端截断。 */
private const val METADATA_BATCH_SIZE = 20

