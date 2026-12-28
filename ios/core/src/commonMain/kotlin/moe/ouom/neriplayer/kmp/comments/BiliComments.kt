package moe.ouom.neriplayer.kmp.comments

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.bilibili.BiliVideoId
import moe.ouom.neriplayer.kmp.bilibili.requireBiliOk
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.appendQuery
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.list
import moe.ouom.neriplayer.kmp.net.long
import moe.ouom.neriplayer.kmp.net.string

internal class BiliComments(private val bili: BiliApi) {
    suspend fun page(videoId: String, sort: CommentSort, page: Int): CommentPage =
        load("", page, target(videoId) + ("sort" to if (sort == CommentSort.NEWEST) "0" else "1"))

    suspend fun replies(videoId: String, rootId: String, page: Int): CommentPage =
        load("/reply", page, target(videoId) + ("root" to rootId))

    suspend fun setLiked(videoId: String, commentId: String, liked: Boolean, userId: String) {
        bili.act("$URL/action", target(videoId) + mapOf("rpid" to commentId, "action" to if (liked) "1" else "0"), userId)
    }

    /**
     * [parentId] 是被回复的那条，[rootId] 是它所在的楼；都为空就是直接评论视频。
     *
     * 返回刚发出去的那条；平台要先审核时可能没有
     */
    suspend fun send(videoId: String, text: String, rootId: String?, parentId: String?, userId: String): SongComment? {
        val sent = bili.act(
            "$URL/add",
            target(videoId) + mapOf("message" to text, "root" to (rootId ?: "0"), "parent" to (parentId ?: rootId ?: "0"), "plat" to "1"),
            userId
        )
        return sent["data"]["reply"]?.toComment()
    }

    private suspend fun load(path: String, page: Int, params: Map<String, String>): CommentPage =
        bili.get(appendQuery(URL + path, params + mapOf("pn" to "$page", "ps" to "$COMMENT_PAGE_SIZE"))).requireBiliOk("comments").toPage(page)

    private fun target(videoId: String): Map<String, String> {
        val aid = BiliVideoId.toAid(BiliVideoId.legacy(videoId)?.first ?: videoId)
            ?: throw NeriException(ErrorKind.UNAVAILABLE, "not a bilibili video: $videoId")
        return mapOf("type" to "1", "oid" to "$aid")
    }

    private fun JsonObject.toPage(page: Int): CommentPage {
        val data = this["data"]
        val comments = data.list("replies").mapNotNull { it.toComment() }
        val total = data["page"].long("count") ?: -1
        return CommentPage(
            comments = comments,
            total = total,
            hasMore = comments.isNotEmpty() && (page - 1L) * COMMENT_PAGE_SIZE + comments.size < total,
            cursor = null,
            root = data["root"]?.toComment(withPreviews = false)
        )
    }

    private fun JsonElement.toComment(withPreviews: Boolean = true): SongComment? {
        val member = this["member"]
        val content = this["content"]
        return SongComment(
            id = (long("rpid") ?: return null).toString(),
            userName = member.string("uname").orEmpty(),
            avatarUrl = httpsUrl(member.string("avatar")),
            userLevel = member["level_info"].int("current_level") ?: 0,
            text = content.string("message").orEmpty(),
            likes = long("like") ?: 0,
            isLiked = int("action") == 1,
            replyCount = long("rcount") ?: long("count") ?: 0,
            timeMs = (long("ctime") ?: 0) * 1000,
            previews = if (withPreviews) list("replies").mapNotNull { it.toComment(false) } else emptyList(),
            emotes = (content["emote"] as? JsonObject).orEmpty().mapNotNull { (token, value) -> httpsUrl(value.string("url"))?.let { CommentEmote(token, it) } },
            pictures = content.list("pictures").mapNotNull { picture ->
                httpsUrl(picture.string("img_src"))?.let { CommentPicture(it, picture.int("img_width") ?: 0, picture.int("img_height") ?: 0) }
            }
        )
    }

    private companion object {
        const val URL = "https://api.bilibili.com/x/v2/reply"
    }
}
