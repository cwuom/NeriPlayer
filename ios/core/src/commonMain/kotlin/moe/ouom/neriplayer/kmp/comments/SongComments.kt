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
 * 网易云发评论、点赞和收藏歌单时要带的校验码，由官网自己的脚本算出来。
 *
 * 核心里没有网页环境，由系统那边打开网页取；取不到就交回 null。[userAgent] 不是 null 时网页要用它打开，和带着校验码的请求对得上
 */
interface NeteaseGuard {
    fun token(userAgent: String?, done: (String?) -> Unit)
}

/** 歌曲评论：网易云、B 站和给得出评论的模组音源都能看，登录后还能点赞、回复和发言 */
class SongComments internal constructor(private val netease: NeteaseComments, private val bili: BiliComments) {
    /** 模组系统创建得晚一些，建好以后接上 */
    internal var mods: ModCommentDesk? = null

    fun isAvailable(song: Song): Boolean = when (song.platform) {
        Platform.NETEASE, Platform.BILIBILI -> true
        Platform.MOD -> modRights(song) != null
        else -> false
    }

    /** 模组平台的评论能做什么，别的平台只看登录了没有，这里为 null */
    fun modRights(song: Song): CommentRights? = if (song.platform == Platform.MOD) mods?.rights(song) else null

    /** 一条最多写多少字 */
    fun lengthLimit(song: Song): Int = if (song.platform == Platform.NETEASE) 140 else 1000

    fun useGuard(guard: NeteaseGuard) { netease.guard = guard }

    fun sorts(song: Song): List<CommentSort> = CommentSort.available(song.platform)

    /** [page] 从 1 开始，[cursor] 是上一页给的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun page(song: Song, sort: CommentSort, page: Int, cursor: String?): CommentPage = load(song) {
        when (song.platform) {
            Platform.NETEASE -> netease.page(song, sort, page, cursor)
            Platform.MOD -> desk().page(song, sort, page)
            else -> bili.page(song.id, sort, page)
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun replies(song: Song, rootId: String, page: Int, cursor: String?): CommentPage = load(song) {
        when (song.platform) {
            Platform.NETEASE -> netease.replies(song, rootId, cursor)
            Platform.MOD -> desk().page(song, CommentSort.HOT, page, parent = rootId)
            else -> bili.replies(song.id, rootId, page)
        }
    }

    /** [userId] 是点这一下的账号，平台那边已经换了人就不发。模组的登录由它自己管，这里核对不了 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun setLiked(song: Song, commentId: String, liked: Boolean, userId: String) = load(song) {
        when (song.platform) {
            Platform.NETEASE -> netease.setLiked(song, commentId, liked, userId)
            Platform.MOD -> desk().setLiked(song, commentId, liked)
            else -> bili.setLiked(song.id, commentId, liked, userId)
        }
    }

    /** 平台没有把发出去的那条还回来时是 null。[userId] 是写这句话的账号，和 [setLiked] 一样要对得上 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun send(song: Song, text: String, rootId: String?, parentId: String?, userId: String): SongComment? = load(song) {
        when (song.platform) {
            Platform.NETEASE -> netease.send(song, text, parentId ?: rootId, userId)
            Platform.MOD -> {
                desk().send(song, text, parentId ?: rootId)
                null
            }
            else -> bili.send(song.id, text, rootId, parentId, userId)
        }
    }

    private fun desk(): ModCommentDesk = mods ?: throw NeriException(ErrorKind.UNAVAILABLE, "mods are not ready")

    private suspend fun <T> load(song: Song, block: suspend () -> T): T = guarded {
        if (!isAvailable(song)) throw NeriException(ErrorKind.UNAVAILABLE, "no comments on ${song.platform}")
        withContext(Dispatchers.Default) { block() }
    }
}
