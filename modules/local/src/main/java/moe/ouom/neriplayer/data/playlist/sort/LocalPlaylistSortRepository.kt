package moe.ouom.neriplayer.data.playlist.sort

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder

private const val TAG = "LocalPlaylistSort"
private val SortOrdersKey = stringPreferencesKey("sort_orders_v1")
private val sortJson = Json { ignoreUnknownKeys = true }

private val Context.localPlaylistSortDataStore by preferencesDataStore(
    name = "local_playlist_sort",
    corruptionHandler = ReplaceFileCorruptionHandler {
        NPLogger.e(TAG, "local playlist sort DataStore is corrupted", it)
        emptyPreferences()
    }
)

/**
 * 每个本地歌单记住自己的排序方式
 *
 * 用独立 DataStore 存一个 JSON 映射而不是加 Room 列：排序是纯展示偏好，
 * 不参与同步合并，也不值得为它升级数据库版本和补迁移
 */
class LocalPlaylistSortRepository(context: Context) {
    private val appContext = context.applicationContext

    fun sortOrderFlow(playlistId: Long): Flow<LocalPlaylistSortOrder> =
        appContext.localPlaylistSortDataStore.data
            .map { prefs -> decodeLocalPlaylistSortOrders(prefs[SortOrdersKey]).also { cache = it } }
            .map { orders -> orders[playlistId] ?: LocalPlaylistSortOrder.Default }
            .distinctUntilChanged()

    /** 再次打开歌单时首帧就用上次读到的排序，避免列表先按原顺序画一帧再跳动 */
    fun cachedSortOrder(playlistId: Long): LocalPlaylistSortOrder =
        cache[playlistId] ?: LocalPlaylistSortOrder.Default

    suspend fun setSortOrder(playlistId: Long, order: LocalPlaylistSortOrder) {
        appContext.localPlaylistSortDataStore.edit { prefs ->
            val next = updateLocalPlaylistSortOrders(decodeLocalPlaylistSortOrders(prefs[SortOrdersKey]), playlistId, order)
            if (next.isEmpty()) prefs.remove(SortOrdersKey) else prefs[SortOrdersKey] = encodeLocalPlaylistSortOrders(next)
        }
    }

    private companion object {
        @Volatile
        var cache: Map<Long, LocalPlaylistSortOrder> = emptyMap()
    }
}

/** 默认顺序不落盘，歌单删除后残留的条目也只有几十字节 */
internal fun updateLocalPlaylistSortOrders(
    current: Map<Long, LocalPlaylistSortOrder>,
    playlistId: Long,
    order: LocalPlaylistSortOrder
): Map<Long, LocalPlaylistSortOrder> =
    if (order == LocalPlaylistSortOrder.Default) current - playlistId else current + (playlistId to order)

internal fun encodeLocalPlaylistSortOrders(orders: Map<Long, LocalPlaylistSortOrder>): String =
    sortJson.encodeToString(orders.entries.associate { (id, order) -> id.toString() to order.encode() })

internal fun decodeLocalPlaylistSortOrders(raw: String?): Map<Long, LocalPlaylistSortOrder> {
    if (raw.isNullOrBlank()) return emptyMap()
    return runCatching {
        sortJson.decodeFromString<Map<String, String>>(raw).mapNotNull { (id, value) ->
            val playlistId = id.toLongOrNull() ?: return@mapNotNull null
            val order = LocalPlaylistSortOrder.decode(value)
            if (order == LocalPlaylistSortOrder.Default) null else playlistId to order
        }.toMap()
    }.getOrElse { error ->
        NPLogger.w(TAG, "decode sort orders failed, playlists use the default order", error)
        emptyMap()
    }
}
