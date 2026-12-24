package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind

/** 服务器为当前账号保存的播放队列；[changedBy] 是最后保存它的客户端 */
data class ServerPlayQueue(val songs: List<SongItem>, val currentIndex: Int, val positionMs: Long, val changedBy: String)

/** 跨设备的播放队列、公开分享链接和扫描曲库。都由用户点击触发，不在后台写服务器 */
class SubsonicSession internal constructor(private val repository: SubsonicRepository) {
    private val saving = Mutex()

    /** 没有保存过队列时返回 null */
    suspend fun playQueue(profileId: String): ServerPlayQueue? {
        // 有的服务器没存过队列时，整个字段都不给
        val queue = repository.call(profileId, "getPlayQueue").optJSONObject("playQueue") ?: return null
        val songs = queue.collectionRows("entry").map { repository.mapSong(profileId, it) }
        if (songs.isEmpty()) return null
        val current = queue.optString("current")
        // 协议只记当前歌曲的 ID；队列里有重复的歌时从第一次出现的位置继续
        val index = songs.indexOfFirst { ServerSongRef.from(it)?.songId == current }
        return ServerPlayQueue(songs, index.coerceAtLeast(0),
            if (index < 0) 0L else queue.optLong("position").coerceAtLeast(0L), queue.optString("changedBy"))
    }

    /**
     * 只有这台服务器的歌曲能存上去。当前歌曲来自别处时从它后面最近的一首开始，进度归零。
     * 返回保存的数量，没有可保存的歌曲时不发请求。连着保存几次时按先后发送，较早的队列不会最后才到服务器。
     */
    suspend fun savePlayQueue(profileId: String, songs: List<SongItem>, currentIndex: Int, positionMs: Long): Int {
        val refs = songs.withIndex().mapNotNull { (index, song) ->
            ServerSongRef.from(song)?.takeIf { it.profileId == profileId }?.let { index to it.songId }
        }
        if (refs.isEmpty()) return 0
        val current = refs.indexOfFirst { it.first >= currentIndex }.takeIf { it >= 0 } ?: refs.lastIndex
        val window = queueWindow(refs.size, current)
        val position = if (refs[current].first == currentIndex) positionMs.coerceAtLeast(0L) else 0L
        saving.withLock {
            repository.call(profileId, "savePlayQueue", mapOf("current" to refs[current].second, "position" to position.toString()),
                mapOf("id" to refs.slice(window).map { it.second }))
        }
        NPLogger.i(TAG, "已保存播放队列到服务器: profile=$profileId, saved=${window.count()}, queue=${songs.size}")
        return window.count()
    }

    /** 公开链接，拿到链接的人不登录也能听；地址由服务器给出 */
    suspend fun share(song: ServerSongRef): String = share(song.profileId, listOf(song.songId))

    /**
     * 专辑或歌单的公开链接。Navidrome 认得它们的 ID，歌单以后的改动也会反映在链接里；
     * 协议只保证歌曲 ID，其他服务器可能把歌单的 ID 当成别的歌曲，所以逐首分享
     */
    suspend fun share(collection: ServerAlbum): String {
        val profileId = collection.profileId
        if (repository.call(profileId, "ping").optString("type").equals("navidrome", ignoreCase = true)) {
            return share(profileId, listOf(collection.id))
        }
        // 歌单按服务器此刻给出的行来，界面上的列表去掉了重复的歌，也可能是一分钟前的
        val songs = if (collection.playlist) repository.playlistRows(collection).songIds
            else repository.browse(repository.songsKey(collection)).songs.mapNotNull { ServerSongRef.from(it)?.songId }
        if (songs.isEmpty()) throw SubsonicException(-1, "没有可以分享的歌曲")
        // 只分享一部分的话，拿到链接的人不会知道少了歌
        if (songs.size > QUEUE_LIMIT) throw SubsonicException(-1, "歌曲太多，一次分享不了", SubsonicFailureKind.TOO_MANY_SONGS)
        return share(profileId, songs)
    }

    private suspend fun share(profileId: String, ids: List<String>): String =
        repository.call(profileId, "createShare", lists = mapOf("id" to ids)).requiredCollection("shares")
            .collectionRows("share").firstOrNull()?.optString("url")
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: throw SubsonicException(-1, "服务器没有返回分享链接")

    /** 需要管理员账号；服务器在后台扫描，这里不等它结束 */
    suspend fun startScan(profileId: String) {
        repository.call(profileId, "startScan")
        NPLogger.i(TAG, "已让服务器扫描曲库: profile=$profileId")
    }

    companion object {
        private const val TAG = "NERI-SubsonicSession"
        // 参数都在地址里，200 首约 6 KB，不超过常见反向代理的 8 KB 上限
        internal const val QUEUE_LIMIT = 200
        private const val QUEUE_BEFORE_CURRENT = 20

        /** 队列太长时留下当前歌曲前面的少量和后面的大部分 */
        internal fun queueWindow(size: Int, current: Int): IntRange {
            val start = (current - QUEUE_BEFORE_CURRENT).coerceAtMost(size - QUEUE_LIMIT).coerceAtLeast(0)
            return start until minOf(size, start + QUEUE_LIMIT)
        }
    }
}

/** 服务器关闭了分享功能时，接口返回 501 或者不存在 */
fun isServerShareDisabled(error: Throwable): Boolean =
    error is SubsonicException && error.httpStatus in setOf(404, 501)
