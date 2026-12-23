package moe.ouom.neriplayer.kmp.comments

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded

/**
 * 网易云发评论和点赞时要带的校验码，由官网自己的脚本算出来。
 *
 * 核心里没有网页环境，由系统那边打开网页取；取不到就交回 null
 */
interface NeteaseGuard {
    fun token(done: (String?) -> Unit)
}

/** 歌曲评论：网易云和 B 站都能看，登录后还能点赞、回复和发言 */
class SongComments internal constructor(private val netease: NeteaseComments, private val bili: BiliComments) {
    fun isAvailable(song: Song): Boolean = song.platform == Platform.NETEASE || song.platform == Platform.BILIBILI

    /** 一条最多写多少字 */
    fun lengthLimit(song: Song): Int = if (song.platform == Platform.NETEASE) 140 else 1000

    fun useGuard(guard: NeteaseGuard) { netease.guard = guard }

    fun sorts(song: Song): List<CommentSort> = CommentSort.available(song.platform)

    /** [page] 从 1 开始，[cursor] 是上一页给的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun page(song: Song, sort: CommentSort, page: Int, cursor: String?): CommentPage = load(song) {
        if (song.platform == Platform.NETEASE) netease.page(song.id, sort, page, cursor) else bili.page(song.id, sort, page)
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun replies(song: Song, rootId: String, page: Int, cursor: String?): CommentPage = load(song) {
        if (song.platform == Platform.NETEASE) netease.replies(song.id, rootId, cursor) else bili.replies(song.id, rootId, page)
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setLiked(song: Song, commentId: String, liked: Boolean) = load(song) {
        if (song.platform == Platform.NETEASE) netease.setLiked(song.id, commentId, liked) else bili.setLiked(song.id, commentId, liked)
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun send(song: Song, text: String, rootId: String?, parentId: String?): SongComment? = load(song) {
        if (song.platform == Platform.NETEASE) netease.send(song.id, text, parentId ?: rootId) else bili.send(song.id, text, rootId, parentId)
    }

    private suspend fun <T> load(song: Song, block: suspend () -> T): T = guarded {
        if (!isAvailable(song)) throw NeriException(ErrorKind.UNAVAILABLE, "no comments on ${song.platform}")
        withContext(Dispatchers.Default) { block() }
    }
}
