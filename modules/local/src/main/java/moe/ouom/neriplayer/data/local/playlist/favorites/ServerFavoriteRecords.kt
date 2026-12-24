package moe.ouom.neriplayer.data.local.playlist.favorites

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.IOException
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/**
 * 保存每台服务器的 [ServerFavoriteRecord]
 *
 * 用户点的喜欢和取消在歌单提交时就由 [record] 记下，断网或关掉应用后也能接着写到服务器
 */
class ServerFavoriteRecords internal constructor(openPreferences: () -> SharedPreferences) {
    private val preferences by lazy(openPreferences)

    /** 打开同步后才开始记录点击 */
    @Synchronized
    internal fun start() {
        if (!isActive()) preferences.edit { putBoolean(ACTIVE, true) }
    }

    @Synchronized
    internal fun isActive(): Boolean = preferences.getBoolean(ACTIVE, false)

    @Synchronized
    internal fun clear() {
        if (preferences.all.isNotEmpty()) preferences.edit { clear() }
    }

    @Synchronized
    internal fun read(profileId: String): ServerFavoriteRecord = ServerFavoriteRecord(
        known = preferences.getStringSet(KNOWN + profileId, null).orEmpty().toSet(),
        taps = taps(profileId),
        held = preferences.getBoolean(HELD + profileId, false)
    )

    @Synchronized
    internal fun save(profileId: String, known: Set<String>, held: Boolean) = write {
        putStringSet(KNOWN + profileId, known)
        putBoolean(HELD + profileId, held)
    }

    /**
     * 对 [songIds] 的点击 [liked] 服务器已经答复；写入途中用户又改了主意的点击留到下次
     *
     * [starred] 是答复之后有没有星标：服务器说没有这首歌时，点了喜欢也不会有
     */
    @Synchronized
    internal fun settle(profileId: String, songIds: Set<String>, liked: Boolean, starred: Boolean = liked) {
        val before = read(profileId)
        val taps = before.taps.filterNot { (id, tapped) -> tapped == liked && id in songIds }
        val known = if (starred) before.known + songIds else before.known - songIds
        if (taps == before.taps && known == before.known) return
        write {
            putTaps(profileId, taps)
            putStringSet(KNOWN + profileId, known)
        }
    }

    /** 不再当成服务器上有过的歌；用户的点击留着 */
    @Synchronized
    internal fun forget(profileId: String, songIds: Set<String>) {
        val known = read(profileId).known
        if (known.any(songIds::contains)) write { putStringSet(KNOWN + profileId, known - songIds) }
    }

    /**
     * 在提交锁内、新列表公开之前调用，所以先读列表再读记录的人不会漏掉一次点击
     *
     * 不是用户点的改动（云同步、恢复备份、服务器同步过来的）会让同一首歌之前的点击作废
     */
    @Synchronized
    internal fun record(before: List<LocalPlaylist>, after: List<LocalPlaylist>, byUser: Boolean) {
        if (!isActive()) return
        val old = FavoritesPlaylist.firstOrNull(before)?.songs.orEmpty()
        val new = FavoritesPlaylist.firstOrNull(after)?.songs.orEmpty()
        if (old === new) return
        val oldIds = serverSongIds(old)
        val newIds = serverSongIds(new)
        // 条数没少只是身份变了，说明是更新歌曲资料，不是取消收藏
        val unliked = byUser && new.size < old.size
        for (profileId in oldIds.keys + newIds.keys) {
            val removed = oldIds[profileId].orEmpty() - newIds[profileId].orEmpty()
            val added = newIds[profileId].orEmpty() - oldIds[profileId].orEmpty()
            if (removed.isEmpty() && added.isEmpty()) continue
            val taps = taps(profileId) - removed - added
            saveTaps(profileId, taps + (if (byUser) added.associateWith { true } else emptyMap()) +
                (if (unliked) removed.associateWith { false } else emptyMap()))
        }
    }

    private fun taps(profileId: String): Map<String, Boolean> =
        preferences.getStringSet(TAPS + profileId, null).orEmpty().associate { it.drop(1) to it.startsWith(LIKED) }

    private fun saveTaps(profileId: String, taps: Map<String, Boolean>) {
        if (taps.isNotEmpty() || preferences.contains(TAPS + profileId)) write { putTaps(profileId, taps) }
    }

    private fun SharedPreferences.Editor.putTaps(profileId: String, taps: Map<String, Boolean>) {
        if (taps.isEmpty()) remove(TAPS + profileId)
        else putStringSet(TAPS + profileId, taps.map { (id, liked) -> (if (liked) LIKED else UNLIKED) + id }.toSet())
    }

    /** 应用随时可能被结束，不能等后台慢慢写；存不下来时让这次同步失败，不能接着按没记下的状态改动两边 */
    private fun write(change: SharedPreferences.Editor.() -> Unit) {
        if (!preferences.edit().apply(change).commit()) throw IOException("Server favorite records not saved")
    }

    companion object {
        private const val ACTIVE = "active"
        private const val KNOWN = "known:"
        private const val TAPS = "taps:"
        private const val HELD = "held:"
        private const val LIKED = "+"
        private const val UNLIKED = "-"

        @Volatile
        private var instance: ServerFavoriteRecords? = null

        /** 歌单仓库和收藏同步共用同一份，读写才能互相排队 */
        fun getInstance(context: Context): ServerFavoriteRecords = instance ?: synchronized(this) {
            val application = context.applicationContext
            instance ?: ServerFavoriteRecords {
                application.getSharedPreferences("server_favorite_sync", Context.MODE_PRIVATE)
            }.also { instance = it }
        }
    }
}
