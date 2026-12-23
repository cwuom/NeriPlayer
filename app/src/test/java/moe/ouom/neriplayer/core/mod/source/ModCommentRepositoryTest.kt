package moe.ouom.neriplayer.core.mod.source

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.comments.CommentError
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.comments.CommentReplyTarget
import moe.ouom.neriplayer.data.model.comments.CommentSort
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.source.ModComment
import moe.ouom.neriplayer.mod.source.ModCommentPage
import moe.ouom.neriplayer.mod.source.ModCommentQuote
import moe.ouom.neriplayer.mod.source.ModCommentRights
import moe.ouom.neriplayer.mod.source.ModCommentSignInException
import moe.ouom.neriplayer.mod.source.ModComments
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.ui.viewmodel.toCommentError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

class ModCommentRepositoryTest {
    private val asked = mutableListOf<String>()
    private var rights: ModCommentRights? = ModCommentRights(write = true, like = false)
    private var failure: IOException? = null
    private val reply = ModComment("2", "乙", text = "同意", quote = ModCommentQuote("甲", "好听"))
    private val page = ModCommentPage(
        listOf(ModComment("1", "甲", "u1", "https://a.b/1.jpg", "好听", 5L, 3L, true, 4L, listOf(reply), images = listOf("https://a.b/2.jpg"))),
        total = 9L, hasMore = true
    )
    private val comments = mock(ModComments::class.java, Answer { call ->
        if (call.method.name == "rights") return@Answer rights
        failure?.let { throw it }
        val target = call.arguments[0] as ModTarget
        val values = call.arguments.drop(1).takeWhile { it !is kotlin.coroutines.Continuation<*> }
        asked += "${call.method.name} ${target.modId} ${target.id} ${target.title} $values"
        if (call.method.name == "load") page else Unit
    })
    private val repository = ModCommentRepository(comments)
    private val ref = ModSongRef("a.b", "歌 7")
    private val song = SongItem(ref.numericId, "晴天", "", "", 0, 0, null, channelId = ModSongRef.CHANNEL, audioId = ref.audioId)
    private val source get() = modCommentSource(song, ref, comments)!!

    @Test
    fun theSourceSaysWhatThePlatformCanDo() {
        assertEquals(listOf(CommentPlatform.MOD, true, false), listOf(source.platform, source.canWrite, source.canLike))
        assertFalse("two songs do not share their comments", source.key == modCommentSource(song, ModSongRef("a.b", "8"), comments)!!.key)
        rights = null
        assertNull("there is no comments button", modCommentSource(song, ref, comments))
    }

    @Test
    fun commentsAreShownLikeThoseOfOtherPlatforms() = runBlocking {
        val loaded = repository.loadComments(source, page = 2, pageSize = 20, forceRefresh = false, sort = CommentSort.NEWEST, cursor = null)
        assertEquals(listOf(9L, true, 2), listOf(loaded.total, loaded.hasMore, loaded.page))
        val first = loaded.comments.single()
        assertEquals(listOf("甲", "u1", "好听", 3L, 4L, true, null), first.run { listOf(username, userId, content, likeCount, replyCount, isLiked, rootId) })
        assertEquals("https://a.b/2.jpg", first.images.single().url)
        val below = first.previewReplies.single()
        assertEquals(listOf("乙", "1", "好听"), listOf(below.username, below.rootId, below.quotedComments.single().content))

        assertEquals("7", repository.loadReplies(source, "7", page = 1, pageSize = 10, cursor = null).comments.single().rootId)
        repository.sendComment(source, "真好", null)
        repository.sendComment(source, "对", CommentReplyTarget("1", "1", "甲"))
        repository.setLiked(source, "1", liked = true)
        assertEquals(
            listOf(
                "load a.b 歌 7 晴天 [2, Newest, null]", "load a.b 歌 7 晴天 [1, Hot, 7]", "send a.b 歌 7 晴天 [真好, null]",
                "send a.b 歌 7 晴天 [对, 1]", "like a.b 歌 7 晴天 [1, true]"
            ), asked
        )
    }

    @Test
    fun aFailureSaysWhatTheUserCanDoAboutIt() {
        fun reason(error: IOException): CommentError {
            failure = error
            return toCommentError(runCatching { runBlocking { repository.sendComment(source, "a", null) } }.exceptionOrNull()!!)
        }
        assertEquals(CommentError.PERMISSION, reason(ModCommentSignInException()))
        assertEquals(CommentError.PERMISSION, reason(ModCallException("expired", ModCallException.EXPIRED)))
        assertEquals(CommentError.API, reason(ModCallException("no")))
        assertEquals(CommentError.NETWORK, reason(IOException("offline")))
    }

    @Test
    fun aSongWithoutAModIsNeverAskedFor() {
        val broken = source.copy(secondaryId = "1")
        assertTrue(runCatching { runBlocking { repository.setLiked(broken, "1", true) } }.exceptionOrNull() is IOException)
        assertTrue(asked.isEmpty())
    }
}
