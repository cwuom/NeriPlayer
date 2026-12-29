package moe.ouom.neriplayer.kmp.comments

import moe.ouom.neriplayer.kmp.model.Platform

enum class CommentSort {
    HOT, NEWEST,
    /** 只有网易云有 */
    RECOMMENDED;

    companion object {
        fun available(platform: Platform): List<CommentSort> = if (platform == Platform.NETEASE) entries else listOf(HOT, NEWEST)
    }
}

/** 正文里的 [token] 要换成 [url] 的小图 */
data class CommentEmote(val token: String, val url: String)

data class CommentPicture(val url: String, val width: Int, val height: Int)

data class SongComment(
    val id: String,
    val userName: String,
    val avatarUrl: String?,
    /** 0 表示平台没给 */
    val userLevel: Int,
    val text: String,
    val likes: Long,
    val isLiked: Boolean,
    val replyCount: Long,
    /** 0 表示平台没给 */
    val timeMs: Long,
    /** 网易云的评论可以引用另一条；原评论被删后只剩名字 */
    val quotedName: String? = null,
    val quotedText: String? = null,
    /** 平台随评论一起给的前几条回复 */
    val previews: List<SongComment> = emptyList(),
    val emotes: List<CommentEmote> = emptyList(),
    val pictures: List<CommentPicture> = emptyList()
)

data class CommentPage(
    val comments: List<SongComment>,
    /** -1 表示平台没给 */
    val total: Long,
    val hasMore: Boolean,
    /** 下一页要带回来 */
    val cursor: String?,
    /** 读回复时平台一起给的主评论，点没点过赞以它为准 */
    val root: SongComment? = null
)

const val COMMENT_PAGE_SIZE: Int = 20
