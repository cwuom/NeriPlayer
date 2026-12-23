package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.audio.ModStreams
import moe.ouom.neriplayer.mod.store.InstalledMod

data class ModComment(
    val id: String,
    val author: String,
    val authorId: String? = null,
    val avatarUrl: String? = null,
    val text: String = "",
    /** 发布时间，毫秒 */
    val time: Long? = null,
    val likes: Long = 0L,
    val liked: Boolean = false,
    /** 有多少条回复，不知道时是空的 */
    val replyCount: Long? = null,
    /** 直接显示在下面的几条 */
    val replies: List<ModComment> = emptyList(),
    /** 回复的是谁、说了什么 */
    val quote: ModCommentQuote? = null,
    val images: List<String> = emptyList()
)

data class ModCommentQuote(val author: String, val text: String)

data class ModCommentPage(val comments: List<ModComment>, val total: Long?, val hasMore: Boolean)

enum class ModCommentSort(val id: String) { Hot("hot"), Newest("new") }

/** 这个平台的评论除了看还能做什么。没登录时照样给出来，做的时候再提醒登录 */
data class ModCommentRights(val write: Boolean, val like: Boolean)

class ModCommentSignInException : IOException("sign in to the source first")

/** 模组平台的评论。文字原样当普通文字显示，图片只能来自模组获准联网的主机 */
class ModComments(private val manager: ModManager) {
    private val calls = SourceCalls(manager)

    /** 看不了评论时返回 null */
    fun rights(modId: String): ModCommentRights? = calls.find(modId, "comments")?.let {
        ModCommentRights(write = it.offers("comment"), like = it.offers("likeComment"))
    }

    /** [parent] 不为空时看的是那一条下面的回复 */
    suspend fun load(target: ModTarget, page: Int, sort: ModCommentSort, parent: String? = null): ModCommentPage {
        val mod = find(target, "comments")
        val answer = calls.ask(mod, "comments") {
            put("target", target.describe())
            put("page", page)
            put("sort", sort.id)
            put("parent", parent)
        }
        val comments = listIn(answer, MAX_COMMENTS).mapNotNull { read(mod, it, PREVIEW_REPLIES) }.distinctBy(ModComment::id)
        val fields = answer as? JsonObject
        return ModCommentPage(comments, fields?.amount("total"), comments.isNotEmpty() && fields?.flag("hasMore") == true)
    }

    suspend fun send(target: ModTarget, text: String, replyTo: String?) {
        calls.ask(findSignedIn(target, "comment"), "comment", WRITE_MILLIS) {
            put("target", target.describe())
            put("text", text)
            put("replyTo", replyTo)
        }
    }

    suspend fun like(target: ModTarget, id: String, liked: Boolean) {
        calls.ask(findSignedIn(target, "likeComment"), "likeComment", WRITE_MILLIS) {
            put("target", target.describe())
            put("id", id)
            put("liked", liked)
        }
    }

    private fun find(target: ModTarget, method: String): InstalledMod =
        calls.find(target.modId, method) ?: throw IOException("the source does not support $method")

    private fun findSignedIn(target: ModTarget, method: String): InstalledMod =
        find(target, method).takeIf(InstalledMod::signedIn) ?: throw ModCommentSignInException()

    private fun read(mod: InstalledMod, value: JsonElement, replies: Int): ModComment? {
        val fields = value as? JsonObject ?: return null
        val author = fields["author"]
        val person = author as? JsonObject ?: JsonObject(mapOf("name" to (author ?: JsonPrimitive(""))))
        return ModComment(
            id = fields.identifier() ?: return null,
            author = person.words("name", MAX_NAME_CHARS),
            authorId = person.identifier(),
            avatarUrl = picture(mod, person["avatarUrl"]),
            text = fields.words("text", MAX_COMMENT_CHARS),
            time = fields.amount("time")?.takeIf { it > 0L },
            likes = fields.amount("likes") ?: 0L,
            liked = fields.flag("liked"),
            replyCount = fields.amount("replyCount"),
            replies = (fields["replies"] as? JsonArray).orEmpty().take(replies).mapNotNull { read(mod, it, 0) },
            quote = (fields["quote"] as? JsonObject)?.let { ModCommentQuote(it.names("author").take(MAX_NAME_CHARS), it.words("text", MAX_COMMENT_CHARS)) },
            images = (fields["images"] as? JsonArray).orEmpty().take(MAX_IMAGES).mapNotNull { picture(mod, it) }
        ).takeIf { it.text.isNotBlank() || it.images.isNotEmpty() }
    }

    private fun picture(mod: InstalledMod, value: JsonElement?): String? = (value as? JsonPrimitive)?.contentOrNull
        ?.takeIf { ModStreams.isAllowed(mod, it) }?.let { ModMedia.markOwner(it, mod.id) }

    private companion object {
        const val MAX_COMMENTS = 100
        const val PREVIEW_REPLIES = 3
        const val MAX_IMAGES = 9
        const val MAX_NAME_CHARS = 80
        const val MAX_COMMENT_CHARS = 5_000
    }
}
