package moe.ouom.neriplayer.kmp.comments

import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.comments.neteaseEmoteUrlMap
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.bool
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.kmp.netease.NeteaseEpisodes
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.netease.requireNeteaseDone
import moe.ouom.neriplayer.kmp.netease.requireNeteaseOk

internal class NeteaseComments(
    private val transport: NeteaseTransport, private val episodes: NeteaseEpisodes = NeteaseEpisodes(transport),
    /** 现在登录的是谁，点赞和发言都用这一份 */
    private val login: () -> NeteaseLogin? = { null }
) {
    var guard: NeteaseGuard? = null

    suspend fun setLiked(song: Song, commentId: String, liked: Boolean, userId: String) {
        write(song, userId, "/v1/comment/${if (liked) "like" else "unlike"}", "comment like") {
            put("commentId", commentId)
            put("like", liked)
        }
    }

    /** 发出去的那条平台会原样给回来；要先审核时没有 */
    suspend fun send(song: Song, text: String, replyToId: String?, userId: String): SongComment? =
        write(song, userId, if (replyToId == null) "/resource/comments/add" else "/v1/resource/comments/reply", "comment send") {
            put("content", text)
            replyToId?.let { put("commentId", it) }
        }["comment"]?.toComment()

    /** 找单集的评论区要一会儿，开始前和中途换了账号都不发，免得用另一个人的名字说话 */
    private suspend fun write(song: Song, userId: String, path: String, label: String, params: JsonObjectBuilder.() -> Unit): JsonObject {
        val login = login()?.takeIf { it.userId.toString() == userId } ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "not signed in to this netease account")
        val thread = thread(song)
        // 校验码会过期，最后才取
        val token = verifiedToken()
        return transport.weapi(path, login.session) {
            put("threadId", thread)
            params()
            put("checkToken", token)
        }.requireNeteaseDone(label)
    }

    private suspend fun verifiedToken(): String {
        if (guard == null) throw NeriException(ErrorKind.UNAVAILABLE, "no comment guard")
        return checkToken(userAgent = null) ?: throw NeriException(ErrorKind.BAD_RESPONSE, "netease comment verification unavailable")
    }

    /** 现取一段校验码，取不到或等太久时是 null。[userAgent] 见 [NeteaseGuard] */
    suspend fun checkToken(userAgent: String?): String? {
        val source = guard ?: return null
        val token = withTimeoutOrNull(GUARD_TIMEOUT_MS) {
            suspendCancellableCoroutine { waiting -> source.token(userAgent) { if (waiting.isActive) waiting.resume(it) } }
        }
        return token?.takeIf { it.isNotBlank() }
    }

    /** [page] 从 1 开始。最新排序按时间往回翻，必须带上一页的游标 */
    suspend fun page(song: Song, sort: CommentSort, page: Int, cursor: String?): CommentPage {
        val offset = (page - 1L) * COMMENT_PAGE_SIZE
        val root = transport.api(
            "/v2/resource/comments",
            mapOf(
                "threadId" to thread(song),
                "pageNo" to page.toString(),
                "pageSize" to COMMENT_PAGE_SIZE.toString(),
                "sortType" to when (sort) { CommentSort.HOT -> "2"; CommentSort.NEWEST -> "3"; CommentSort.RECOMMENDED -> "99" },
                "cursor" to when (sort) {
                    CommentSort.HOT -> "normalHot#$offset"
                    CommentSort.NEWEST -> cursor ?: "0"
                    CommentSort.RECOMMENDED -> offset.toString()
                },
                "showInner" to "true"
            )
        ).requireNeteaseOk("comments")
        val data = root["data"]
        val comments = data.list("comments").mapNotNull { it.toComment() }
        val next = data.string("cursor")
        return CommentPage(
            comments = comments,
            total = data.long("totalCount") ?: data.long("total") ?: -1,
            // 游标没有往前走说明到底了，照着翻会一直拿到同一页
            hasMore = data.bool("hasMore") && comments.isNotEmpty() && (sort != CommentSort.NEWEST || (next != null && next != cursor)),
            cursor = next
        )
    }

    suspend fun replies(song: Song, rootId: String, cursor: String?): CommentPage {
        val thread = thread(song)
        val data = transport.weapi("/resource/comment/floor/get") {
            put("threadId", thread)
            put("parentCommentId", rootId)
            put("limit", COMMENT_PAGE_SIZE)
            put("time", cursor ?: "-1")
        }.requireNeteaseOk("replies")["data"]
        val comments = data.list("comments").mapNotNull { it.toComment() }
        val next = data.long("time")?.takeIf { it > 0 }?.toString() ?: comments.lastOrNull()?.timeMs?.toString()
        return CommentPage(
            comments = comments,
            total = data.long("totalCount") ?: -1,
            hasMore = data.bool("hasMore") && comments.isNotEmpty() && next != cursor,
            cursor = next,
            root = data["ownerComment"]?.toComment(withPreviews = false)
        )
    }

    /** 播客的一期换成节目编号。说不准是不是普通歌曲时直接失败，不退回歌曲的评论区，不然看到的是空的，发的也去错了地方 */
    internal suspend fun thread(song: Song): String {
        val programId = if (song.mayBeEpisode) episodes.programId(song) else null
        return if (programId == null) SONG_THREAD + song.id else EPISODE_THREAD + programId
    }

    private fun JsonElement.toComment(withPreviews: Boolean = true): SongComment? {
        val user = this["user"]
        val text = string("content").orEmpty()
        val quoted = list("beReplied").firstOrNull()
        val floor = this["showFloorComment"]
        return SongComment(
            id = (long("commentId") ?: return null).toString(),
            userName = user.string("nickname").orEmpty(),
            avatarUrl = httpsUrl(user.string("avatarUrl")),
            userLevel = user.int("level") ?: 0,
            text = text,
            likes = long("likedCount") ?: 0,
            isLiked = bool("liked"),
            replyCount = long("replyCount") ?: floor.long("replyCount") ?: 0,
            timeMs = long("time") ?: 0,
            quotedName = quoted["user"].string("nickname"),
            quotedText = quoted.string("content")?.takeIf { quoted.int("status") != -5 },
            previews = if (withPreviews) floor.list("comments").mapNotNull { it.toComment(false) } else emptyList(),
            emotes = neteaseEmotes(text + quoted.string("content").orEmpty())
        )
    }

    private companion object {
        const val GUARD_TIMEOUT_MS = 40_000L
        const val SONG_THREAD = "R_SO_4_"

        /** 编号是节目的，不是那期音频对应的歌曲 */
        const val EPISODE_THREAD = "A_DJ_1_"
    }
}

private val BRACKETS = Regex("\\[[^\\[\\]]+]")

internal fun neteaseEmotes(text: String): List<CommentEmote> {
    if ('[' !in text) return emptyList()
    val urls = neteaseEmoteUrlMap()
    return BRACKETS.findAll(text).map { it.value }.distinct()
        .mapNotNull { token -> urls[token.substring(1, token.length - 1)]?.let { CommentEmote(token, it) } }.toList()
}
