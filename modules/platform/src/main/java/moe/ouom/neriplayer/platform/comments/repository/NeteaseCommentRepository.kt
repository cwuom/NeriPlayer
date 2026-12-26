package moe.ouom.neriplayer.platform.comments.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.comments.CommentMemoryCache
import moe.ouom.neriplayer.platform.comments.CommentApiException
import moe.ouom.neriplayer.platform.comments.mapper.parseNeteaseCommentPage
import moe.ouom.neriplayer.platform.comments.mapper.parseNeteaseReplyPage
import moe.ouom.neriplayer.data.model.comments.CommentReplyTarget
import moe.ouom.neriplayer.data.model.comments.commentLengthLimit
import moe.ouom.neriplayer.platform.comments.mapper.neteaseCommentError
import moe.ouom.neriplayer.data.model.comments.CommentPage
import moe.ouom.neriplayer.data.model.comments.CommentError
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.data.model.comments.NeteaseCommentThread
import moe.ouom.neriplayer.data.model.comments.CommentSort
import org.json.JSONObject
import moe.ouom.neriplayer.common.logging.NPLogger

/**
 * 由宿主注入共享客户端，沿用相同的 HTTP、Cookie 和加密链路。
 *
 * [episodeProgramId] 给出播客单集的节目 id，不是播客的歌返回 null
 */
class NeteaseCommentRepository(
    private val cache: CommentMemoryCache,
    private val episodeProgramId: suspend (CommentSource) -> Long? = { null },
    private val clientProvider: () -> NeteaseClient
) : CommentRepository {

    override val platform: CommentPlatform = CommentPlatform.NETEASE

    override suspend fun cachedComments(source: CommentSource, pageSize: Int, sort: CommentSort): CommentPage? {
        require(source.platform == platform)
        return cache.get(source.cacheScope, source.resourceId, 1, sort, pageSize,
            sessionKey = clientProvider().commentCacheSessionKey())
    }

    override suspend fun loadComments(
        source: CommentSource,
        page: Int,
        pageSize: Int,
        forceRefresh: Boolean,
        sort: CommentSort,
        cursor: String?
    ): CommentPage {
        require(source.platform == platform)
        val resourceId = source.resourceId
        val client = clientProvider()
        val sessionKey = client.commentCacheSessionKey()
        if (!forceRefresh) {
            cache.get(source.cacheScope, resourceId, page, sort, pageSize, cursor, sessionKey)?.let { return it }
        }

        // 只记录非敏感上下文, 不打印评论正文 / Cookie (§36)
        NPLogger.d(TAG, "load comments: platform=NETEASE, thread=${source.neteaseThread}, resourceId=$resourceId, page=$page")

        val ref = threadOf(source)
        val raw = withContext(Dispatchers.IO) {
            client.getSongCommentsCancellable(
                songId = ref.id,
                page = page,
                pageSize = pageSize,
                sortType = when (sort) {
                    CommentSort.HOT -> 2
                    CommentSort.NEWEST -> 3
                    CommentSort.RECOMMENDED -> 99
                },
                cursor = cursor,
                thread = ref.kind
            )
        }

        val result = parseNeteaseCommentPage(raw, page = page, pageSize = pageSize)
        requireNeteaseCommentProgress(result, sort, cursor)
        if (sessionKey == client.commentCacheSessionKey()) {
            if (forceRefresh && page == 1) cache.invalidate(source.cacheScope, resourceId)
            cache.put(source.cacheScope, resourceId, page, result, sort, pageSize, cursor, sessionKey)
        }
        return result
    }

    override suspend fun setLiked(source: CommentSource, commentId: String, liked: Boolean) {
        require(source.platform == platform)
        val thread = threadOf(source)
        try {
            val root = JSONObject(withContext(Dispatchers.IO) {
                clientProvider().setSongCommentLiked(thread.id, commentId, liked, thread.kind)
            })
            val code = root.optInt("code", -1)
            if (code != 200) {
                throw CommentApiException(code, neteaseCommentError(code), "NetEase comment like failed: $code")
            }
        } finally {
            forget(source)
        }
    }

    override suspend fun loadReplies(
        source: CommentSource, rootId: String, page: Int, pageSize: Int, cursor: String?
    ): CommentPage {
        require(source.platform == platform && page > 0)
        require(page == 1 || !cursor.isNullOrBlank())
        val thread = threadOf(source)
        val raw = withContext(Dispatchers.IO) {
            clientProvider().getSongCommentReplies(thread.id, rootId, pageSize, cursor, thread.kind)
        }
        val result = parseNeteaseReplyPage(raw, page, pageSize)
        if (result.hasMore && (result.comments.isEmpty() || result.nextCursor == null || result.nextCursor == cursor)) {
            throw CommentApiException(200, CommentError.API, "NetEase replies did not advance")
        }
        return result
    }

    override suspend fun sendComment(source: CommentSource, content: String, target: CommentReplyTarget?) {
        require(source.platform == platform && content.isNotBlank() && content.length <= platform.commentLengthLimit())
        val thread = threadOf(source)
        try {
            val root = JSONObject(withContext(Dispatchers.IO) {
                clientProvider().sendSongComment(thread.id, content, target?.commentId, thread.kind)
            })
            val code = root.optInt("code", -1)
            if (code != 200) {
                throw CommentApiException(code, neteaseCommentError(code), "NetEase comment send failed: $code")
            }
        } finally {
            forget(source)
        }
    }

    /** 同一首歌可能这次当成单集、下次当成歌曲打开，写过以后两份缓存都旧了 */
    private fun forget(source: CommentSource) {
        val kinds = if (source.neteaseThread == NeteaseCommentThread.PODCAST) listOf(NeteaseCommentThread.PODCAST)
        else listOf(NeteaseCommentThread.SONG, NeteaseCommentThread.PODCAST_EPISODE)
        kinds.forEach { cache.invalidate(source.copy(neteaseThread = it).cacheScope, source.resourceId) }
    }

    private class ThreadRef(val kind: NeteaseCommentThread, val id: Long)

    /** 播客的一期换成节目 id。认错了的普通歌曲仍然看歌曲自己的评论 */
    private suspend fun threadOf(source: CommentSource): ThreadRef {
        if (source.neteaseThread != NeteaseCommentThread.PODCAST_EPISODE) return ThreadRef(source.neteaseThread, source.resourceId)
        val programId = try {
            episodeProgramId(source)
        } catch (error: NeteaseApiException) {
            // 只是没找到是哪一期，不能说成评论被删了
            val reason = neteaseCommentError(error.code).takeIf { it != CommentError.NOT_FOUND } ?: CommentError.UNKNOWN
            throw CommentApiException(error.code, reason, "NetEase podcast episode lookup failed: ${error.code}")
        }
        return if (programId == null) ThreadRef(NeteaseCommentThread.SONG, source.resourceId)
        else ThreadRef(NeteaseCommentThread.PODCAST_EPISODE, programId)
    }

    private companion object {
        const val TAG = "NERI-NeteaseComment"
    }
}
