package moe.ouom.neriplayer.data.local.playlist

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist

/**
 * 旧版本「本地文件」歌单里手动添加的歌曲，升级后改到「文件夹」里浏览，为此提醒用户一次
 *
 * 只认升级后第一次启动时已经在歌单里的歌曲：新安装的用户，以及之后才导入歌曲的用户都不提醒
 */
class MovedLocalSongsNotice(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _movedSongCount = MutableStateFlow(prefs.getInt(KEY_MOVED_SONG_COUNT, 0))

    /** 大于 0 表示还没提醒过 */
    val movedSongCount: StateFlow<Int> = _movedSongCount

    /** 歌单没读出来时什么都不记，留到下次启动再看 */
    suspend fun recordOnFirstRun(repository: LocalPlaylistRepository) {
        if (prefs.contains(KEY_MOVED_SONG_COUNT) || !repository.awaitInitialized()) return
        save(LocalFilesPlaylist.firstOrNull(repository.playlists.value)?.songs?.size ?: 0)
    }

    fun dismiss() = save(0)

    private fun save(count: Int) {
        prefs.edit { putInt(KEY_MOVED_SONG_COUNT, count) }
        _movedSongCount.value = count
    }

    private companion object {
        const val PREFS_NAME = "moved_local_songs_notice"
        const val KEY_MOVED_SONG_COUNT = "moved_song_count"
    }
}
