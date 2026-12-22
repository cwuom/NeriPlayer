package moe.ouom.neriplayer.core.download.favorite

import android.content.Context
import androidx.core.content.edit

/** 已加入「我喜欢的音乐」、还没写入下载队列的歌曲，进程退出后靠它继续 */
internal interface PendingFavoriteKeys {
    fun read(): Set<String>

    fun write(keys: Set<String>)
}

internal class StoredPendingFavoriteKeys(context: Context) : PendingFavoriteKeys {
    private val preferences = context.getSharedPreferences("favorite_auto_download", Context.MODE_PRIVATE)

    override fun read(): Set<String> = preferences.getStringSet(KEY, null).orEmpty().toSet()

    override fun write(keys: Set<String>) {
        if (keys != read()) preferences.edit(commit = true) { putStringSet(KEY, keys) }
    }

    private companion object {
        const val KEY = "pending_song_keys"
    }
}
