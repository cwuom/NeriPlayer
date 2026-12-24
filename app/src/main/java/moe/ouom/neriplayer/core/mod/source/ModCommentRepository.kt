package moe.ouom.neriplayer.core.mod.source

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.comments.CommentError
import moe.ouom.neriplayer.data.model.comments.CommentImage
import moe.ouom.neriplayer.data.model.comments.CommentPage
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.comments.CommentQuote
import moe.ouom.neriplayer.data.model.comments.CommentReplyTarget
import moe.ouom.neriplayer.data.model.comments.CommentSort
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.data.model.comments.SongComment
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.source.ModComment
import moe.ouom.neriplayer.mod.source.ModCommentPage
import moe.ouom.neriplayer.mod.source.ModCommentSignInException
import moe.ouom.neriplayer.mod.source.ModCommentSort
import moe.ouom.neriplayer.mod.source.ModComments
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.platform.comments.repository.CommentRepository

/** 模组没做成时说出是哪一类问题，没有平台的错误码 */
internal class ModCommentException(val reason: CommentError, cause: IOException) : IOException(cause.message, cause)

/** 模组平台的歌在哪里看评论。模组没有评论时返回 null，播放页就不出现评论按钮 */
internal fun modCommentSource(song: SongItem, ref: ModSongRef, comments: ModComments): CommentSource? {
    val rights = comments.rights(ref.modId) ?: return null
    return CommentSource(
        CommentPlatform.MOD, ref.numericId, secondaryId = ref.audioId, resourceTitle = song.name,
        canWrite = rights.write, canLike = rights.like
    )
}

/** 把模组给的评论交给应用自己的评论界面。一页有多少条由平台决定 */
internal class ModCommentRepository(private val comments: ModComments) : CommentRepository {
    override val platform = CommentPlatform.MOD

    override suspend fun loadComments(
        source: CommentSource, page: Int, pageSize: Int, forceRefresh: Boolean, sort: CommentSort, cursor: String?
    ): CommentPage = answer {
        val order = if (sort == CommentSort.NEWEST) ModCommentSort.Newest else ModCommentSort.Hot
        comments.load(targetOf(source), page, order).toPage(page, pageSize, rootId = null)
    }

    override suspend fun loadReplies(source: CommentSource, rootId: String, page: Int, pageSize: Int, cursor: String?): CommentPage =
        answer { comments.load(targetOf(source), page, ModCommentSort.Hot, parent = rootId).toPage(page, pageSize, rootId) }

    override suspend fun setLiked(source: CommentSource, commentId: String, liked: Boolean) =
        answer { comments.like(targetOf(source), commentId, liked) }

    override suspend fun sendComment(source: CommentSource, content: String, target: CommentReplyTarget?) =
        answer { comments.send(targetOf(source), content, target?.commentId) }

    private fun targetOf(source: CommentSource): ModTarget {
        val ref = ModSongRef.fromAudioId(source.secondaryId) ?: throw IOException("not a song of a mod")
        return ModTarget(ref.modId, ModTargetKind.Song, ref.songId, source.resourceTitle.orEmpty())
    }

    /** 模组明确说了没成的算平台的问题，别的都说不准，和断网一样提醒用户 */
    private suspend fun <T> answer(call: suspend () -> T): T = try {
        call()
    } catch (error: ModCommentSignInException) {
        throw ModCommentException(CommentError.PERMISSION, error)
    } catch (error: ModCallException) {
        throw ModCommentException(if (error.code == ModCallException.EXPIRED) CommentError.PERMISSION else CommentError.API, error)
    }

    private fun ModCommentPage.toPage(page: Int, pageSize: Int, rootId: String?) =
        CommentPage(comments.map { it.toSongComment(rootId) }, page, pageSize, total, hasMore)

    private fun ModComment.toSongComment(rootId: String?): SongComment = SongComment(
        id = id, userId = authorId, username = author, avatarUrl = avatarUrl, content = text, likeCount = likes, replyCount = replyCount,
        createTime = time, platform = platform, userLevel = null, isLiked = liked,
        quotedComments = listOfNotNull(quote?.let { CommentQuote(it.author, it.text) }),
        previewReplies = replies.map { it.toSongComment(id) }, rootId = rootId, images = images.map { CommentImage(it) }
    )
}
