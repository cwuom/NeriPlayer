package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.kmp.comments.CommentPage
import moe.ouom.neriplayer.kmp.comments.CommentPicture
import moe.ouom.neriplayer.kmp.comments.CommentRights
import moe.ouom.neriplayer.kmp.comments.CommentSort
import moe.ouom.neriplayer.kmp.comments.ModCommentDesk
import moe.ouom.neriplayer.kmp.comments.SongComment
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.source.ModComment
import moe.ouom.neriplayer.mod.source.ModCommentSignInException
import moe.ouom.neriplayer.mod.source.ModCommentSort
import moe.ouom.neriplayer.mod.source.ModComments
import moe.ouom.neriplayer.mod.source.ModTarget

/** 把模组给的评论交给应用自己的评论界面。一页有多少条由平台决定 */
internal class HostComments(private val manager: ModManager, private val songs: SongBridge, private val sources: ModSources) : ModCommentDesk {
    private val comments = ModComments(manager)

    override fun rights(song: Song): CommentRights? {
        val modId = song.modRef?.modId ?: return null
        val rights = comments.rights(modId) ?: return null
        return CommentRights(rights.write, rights.like, needsSignIn = manager.find(modId)?.let(sources::login) != ModSourceLogin.NOT_NEEDED)
    }

    override suspend fun page(song: Song, sort: CommentSort, page: Int, parent: String?): CommentPage {
        val target = targetOf(song)
        val order = if (sort == CommentSort.NEWEST) ModCommentSort.Newest else ModCommentSort.Hot
        // 没取到的原因和这个来源的其他内容分开记，不会互相盖掉
        return sources.browsing(commentsOf(target.modId)) {
            comments.load(target, page, order, parent).let { CommentPage(it.comments.map(::shown), it.total ?: -1L, it.hasMore, cursor = null) }
        }
    }

    override suspend fun setLiked(song: Song, commentId: String, liked: Boolean) = signedIn { comments.like(targetOf(song), commentId, liked) }

    override suspend fun send(song: Song, text: String, replyTo: String?) = signedIn { comments.send(targetOf(song), text, replyTo) }

    private fun targetOf(song: Song): ModTarget =
        ModTarget.of(songs.look(song)) ?: throw NeriException(ErrorKind.UNAVAILABLE, "not a song of a mod")

    private suspend fun signedIn(action: suspend () -> Unit) = modGuarded {
        try {
            action()
        } catch (error: ModCommentSignInException) {
            throw NeriException(ErrorKind.LOGIN_REQUIRED, error.message.orEmpty(), error)
        }
    }

    private fun shown(comment: ModComment): SongComment = SongComment(
        id = comment.id, userName = comment.author, avatarUrl = comment.avatarUrl, userLevel = 0, text = comment.text, likes = comment.likes,
        isLiked = comment.liked, replyCount = comment.replyCount ?: comment.replies.size.toLong(), timeMs = comment.time ?: 0L,
        quotedName = comment.quote?.author, quotedText = comment.quote?.text, previews = comment.replies.map(::shown),
        pictures = comment.images.map { CommentPicture(it, 0, 0) }
    )
}
