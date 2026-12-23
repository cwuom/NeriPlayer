package moe.ouom.neriplayer.core.download.favorite

import android.content.Context
import androidx.core.content.edit

/** 「我喜欢的音乐」里要下载、还没写入下载队列的歌曲，进程退出后靠它继续 */
internal interface PendingFavoriteKeys {
    fun read(): Set<String>

    fun update(change: (Set<String>) -> Set<String>)
}

internal class StoredPendingFavoriteKeys(context: Context) : PendingFavoriteKeys {
    private val preferences = context.getSharedPreferences("favorite_auto_download", Context.MODE_PRIVATE)

    override fun read(): Set<String> = preferences.getStringSet(KEY, null).orEmpty().toSet()

    // 新收藏的歌曲和用户选中的已有歌曲在不同协程里读改写，实例也不是同一个
    override fun update(change: (Set<String>) -> Set<String>) = synchronized(LOCK) {
        val before = read()
        val after = change(before)
        if (after != before) preferences.edit(commit = true) { putStringSet(KEY, after) }
    }

    private companion object {
        const val KEY = "pending_song_keys"
        val LOCK = Any()
    }
}
