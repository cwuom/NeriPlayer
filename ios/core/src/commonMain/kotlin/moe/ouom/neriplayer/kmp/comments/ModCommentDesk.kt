package moe.ouom.neriplayer.kmp.comments

import moe.ouom.neriplayer.kmp.model.Song

/** 除了看，还能对评论做什么。[needsSignIn] 时都要先登录 */
data class CommentRights(val canWrite: Boolean, val canLike: Boolean, val needsSignIn: Boolean)

/** 模组平台的评论 */
internal interface ModCommentDesk {
    /** 看不了评论时返回 null */
    fun rights(song: Song): CommentRights?

    /** [parent] 不为空时看的是那一条下面的回复 */
    suspend fun page(song: Song, sort: CommentSort, page: Int, parent: String? = null): CommentPage
    suspend fun setLiked(song: Song, commentId: String, liked: Boolean)
    suspend fun send(song: Song, text: String, replyTo: String?)
}
