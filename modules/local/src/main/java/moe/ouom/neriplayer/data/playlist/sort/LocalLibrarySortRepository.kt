package moe.ouom.neriplayer.data.playlist.sort

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.data.settings.BackgroundFirstRead

/**
 * 一个文件夹页或专辑页的排序设置
 *
 * [order] 为 null 表示页面自己的默认顺序；[customKeys] 是用户排出来的歌曲先后，切到别的排序后仍然留着
 */
data class LocalLibrarySort(
    val order: LocalPlaylistSortOrder? = null,
    val customKeys: List<String>? = null
)

private val Context.localLibrarySortDataStore by preferencesDataStore(
    name = "local_library_sort",
    corruptionHandler = ReplaceFileCorruptionHandler {
        NPLogger.e(TAG, "local library sort DataStore is corrupted", it)
        emptyPreferences()
    }
)

/**
 * 文件夹页和专辑页各自记住排序方式和自定义顺序
 *
 * 页面上的歌可能来自好几个歌单，没有哪个歌单能存下这份先后，所以单独存；
 * 和歌单的排序方式一样只是展示偏好，不参与同步
 */
class LocalLibrarySortRepository(store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.localLibrarySortDataStore)

    /** 页面在主线程上读它，第一次读取要放到后台，免得同一个线程上再有谁停下来等它时两边等死 */
    private val store: DataStore<Preferences> = BackgroundFirstRead(store)
    private val cache = ConcurrentHashMap<String, LocalLibrarySort>()

    fun sortFlow(pageKey: String): Flow<LocalLibrarySort> =
        store.data
            .map { prefs -> prefs[preferenceKey(pageKey)] }
            .distinctUntilChanged()
            .map(::decodeLocalLibrarySort)
            .onEach { cache[pageKey] = it }

    /** 再次打开时首帧就用上次读到的设置，避免先按默认顺序画一帧再跳动 */
    fun cachedSort(pageKey: String): LocalLibrarySort = cache[pageKey] ?: LocalLibrarySort()

    /** 换排序方式，已经存下的自定义顺序不动 */
    suspend fun setOrder(pageKey: String, order: LocalPlaylistSortOrder?) {
        store.edit { prefs -> prefs.write(pageKey, prefs.read(pageKey).copy(order = order)) }
    }

    /** 把 [keys] 存成自定义顺序并切换过去，返回之前的设置，撤销时交给 [restore] */
    suspend fun saveCustomOrder(pageKey: String, keys: List<String>): LocalLibrarySort {
        var previous = LocalLibrarySort()
        store.edit { prefs ->
            previous = prefs.read(pageKey)
            prefs.write(pageKey, LocalLibrarySort(LocalPlaylistSortOrder.Default, keys))
        }
        return previous
    }

    /**
     * 现在的自定义顺序还是 [savedKeys] 时才换回 [previous]，之后又改过就不动，返回 false
     *
     * 这期间换到别的排序方式的话，排序方式以新的为准，只退回自定义顺序
     */
    suspend fun restore(pageKey: String, savedKeys: List<String>, previous: LocalLibrarySort): Boolean {
        var restored = false
        store.edit { prefs ->
            val current = prefs.read(pageKey)
            restored = current.customKeys == savedKeys
            if (restored) {
                prefs.write(pageKey, if (current.order?.isCustomOrder == true) previous else previous.copy(order = current.order))
            }
        }
        return restored
    }

    private fun Preferences.read(pageKey: String) = decodeLocalLibrarySort(this[preferenceKey(pageKey)])

    private fun MutablePreferences.write(pageKey: String, sort: LocalLibrarySort) {
        val key = preferenceKey(pageKey)
        if (sort == LocalLibrarySort()) remove(key) else this[key] = encodeLocalLibrarySort(sort)
    }
}

private fun preferenceKey(pageKey: String) = stringPreferencesKey(pageKey)

private const val TAG = "LocalLibrarySort"
private val librarySortJson = Json { ignoreUnknownKeys = true }

@Serializable
private class StoredLocalLibrarySort(val order: String? = null, val songs: List<String>? = null)

internal fun encodeLocalLibrarySort(sort: LocalLibrarySort): String =
    librarySortJson.encodeToString(StoredLocalLibrarySort(sort.order?.encode(), sort.customKeys))

internal fun decodeLocalLibrarySort(raw: String?): LocalLibrarySort {
    if (raw.isNullOrBlank()) return LocalLibrarySort()
    return runCatching {
        val stored = librarySortJson.decodeFromString<StoredLocalLibrarySort>(raw)
        LocalLibrarySort(LocalPlaylistSortOrder.decodeOrNull(stored.order), stored.songs)
    }.getOrElse { error ->
        NPLogger.w(TAG, "decode library sort failed, the page uses its default order", error)
        LocalLibrarySort()
    }
}
