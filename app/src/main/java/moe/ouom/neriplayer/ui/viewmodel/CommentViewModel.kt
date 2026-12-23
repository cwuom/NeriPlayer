package moe.ouom.neriplayer.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.source.ModCommentException
import moe.ouom.neriplayer.platform.comments.CommentApiException
import moe.ouom.neriplayer.data.model.comments.COMMENT_PAGE_SIZE
import moe.ouom.neriplayer.data.model.comments.CommentError
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.comments.CommentPage
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.data.model.comments.CommentSort
import moe.ouom.neriplayer.data.model.comments.CommentReplyTarget
import moe.ouom.neriplayer.data.model.comments.commentLengthLimit
import moe.ouom.neriplayer.data.model.comments.SongComment
import moe.ouom.neriplayer.platform.comments.repository.CommentRepository
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.collections.mergeDistinctBy
import moe.ouom.neriplayer.common.concurrent.RequestGeneration
import kotlin.time.Duration.Companion.milliseconds

/**
 * 评论列表的展示状态。
 */
internal enum class CommentListStatus {
    /** 未选择歌曲 (或不支持评论) */
    IDLE,

    /** 首屏加载中 */
    LOADING,

    /** 有评论 */
    SUCCESS,

    /** 加载成功但没有评论 (暂无评论) */
    EMPTY,

    /** 加载失败 (可重试) */
    ERROR
}

/**
 * 评论弹窗的 UI 状态。
 *
 * 注意这里只保存 [CommentError] 这类语义化错误 (不是文案)，
 * 具体提示文案由 UI 层用 stringResource 映射 (§38)。
 */
internal data class CommentUiState(
    val source: CommentSource? = null,
    val status: CommentListStatus = CommentListStatus.IDLE,
    val comments: List<SongComment> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val total: Long? = null,
    val totalIncludingReplies: Long? = null,
    val isRefreshing: Boolean = false,
    val isCheckingCache: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: CommentError? = null,
    val loadMoreError: CommentError? = null,
    val sort: CommentSort = CommentSort.HOT,
    val pendingSort: CommentSort? = null,
    val nextCursor: String? = null,
    val likingIds: Set<String> = emptySet(),
    val likeError: CommentError? = null,
    val likeErrorCode: Int? = null,
    val replyThreads: Map<String, CommentReplyState> = emptyMap(),
    val draft: String = "",
    val replyTarget: CommentReplyTarget? = null,
    val isSending: Boolean = false,
    val sendError: CommentError? = null,
    val sendErrorCode: Int? = null,
    val sendSucceeded: Boolean = false
)

internal data class CommentReplyState(
    val expanded: Boolean = true,
    val comments: List<SongComment> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = true,
    val nextCursor: String? = null,
    val loading: Boolean = false,
    val error: CommentError? = null
)

/**
 * 身份线索补全后需要重新解析，避免继续使用历史打包 id 的旧结果
 */
internal fun isSameCommentSource(a: CommentSource?, b: CommentSource?): Boolean {
    return a == b
}

/**
 * 按 [SongComment.id] 去重合并 (保留既有评论, 新页追加)。
 */
internal fun mergeComments(
    existing: List<SongComment>,
    incoming: List<SongComment>
): List<SongComment> {
    if (incoming.isEmpty()) return existing
    if (existing.isEmpty()) return incoming.distinctBy { it.id }
    return existing.mergeDistinctBy(incoming) { it.id }
}

internal fun hasMoreComments(
    hasMore: Boolean,
    comments: List<SongComment>,
    totalIncludingReplies: Long?
): Boolean {
    if (!hasMore || totalIncludingReplies == null) return hasMore
    // 总数可能包含楼中楼，预览回复已计入 replyCount，不能重复累加
    var remaining = totalIncludingReplies
    for (comment in comments) {
        if (remaining <= 0L) return true
        remaining--
        val replies = comment.replyCount?.coerceAtLeast(0L) ?: 0L
        // 超出总数说明计数不一致，继续沿用接口的分页状态
        if (replies > remaining) return true
        remaining -= replies
    }
    return remaining != 0L
}

/**
 * 异常 -> 语义化评论错误。
 */
internal fun toCommentError(error: Throwable): CommentError = when (error) {
    is CommentApiException -> error.reason
    is ModCommentException -> error.reason
    is IOException -> CommentError.NETWORK
    else -> CommentError.UNKNOWN
}

/**
 * 评论弹窗的 ViewModel。
 *
 * 只依赖评论仓库接口, 完全不接触 PlayerManager / Media3 / 播放状态 (§10/§34)。
 * 所有请求都绑定 (平台 + 资源 id)，歌曲切换后旧结果一律丢弃 (§23/§24)。
 */
internal class CommentViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(CommentUiState())
    val uiState: StateFlow<CommentUiState> = _uiState.asStateFlow()

    /** 当前生效的评论来源, 用于判断异步结果是否过期 */
    private var activeSource: CommentSource? = null

    private var loadJob: Job? = null
    private var loadMoreJob: Job? = null
    private val commentRequests = RequestGeneration()
    private val likeJobs = mutableMapOf<String, Job>()
    private val replyJobs = mutableMapOf<String, Job>()
    private var sendJob: Job? = null

    /** 仓库工厂, 单元测试可替换 (生产环境即按平台分发) */
    internal var repositoryFactory: (CommentPlatform) -> CommentRepository = { AppContainer.commentRepositoryFor(it) }

    /**
     * 歌曲切换 / 打开评论弹窗时调用。
     *
     * 同一首歌重复调用不会重复请求 (§25: 打开弹窗 1 次请求, 重组不重复请求)。
     */
    fun onSourceChanged(source: CommentSource?) {
        if (isSameCommentSource(source, activeSource) &&
            (_uiState.value.status != CommentListStatus.IDLE || _uiState.value.isCheckingCache)
        ) {
            return
        }

        val previous = _uiState.value.takeIf { it.source == source }
        activeSource = source
        commentRequests.advance()
        loadJob?.cancel()
        loadMoreJob?.cancel()
        cancelLikes()
        cancelReplies()
        sendJob?.cancel()

        if (source == null) {
            _uiState.value = CommentUiState()
            return
        }

        _uiState.value = CommentUiState(
            source = source,
            isCheckingCache = true,
            draft = previous?.draft.orEmpty(),
            replyTarget = previous?.replyTarget,
            sendError = previous?.sendError,
            sendErrorCode = previous?.sendErrorCode
        )
        startLoad(source = source, page = 1, forceRefresh = false, cacheFirst = true)
    }

    /**
     * 切换评论排序。
     *
     * 与当前排序 (含切换中的目标排序) 相同、平台不支持该排序, 或有评论正在点赞 / 发送时直接忽略;
     * 新排序出结果前保留旧列表与游标 (只置 pendingSort), 失败时仍可继续浏览原列表。
     */
    fun selectSort(sort: CommentSort) {
        val source = activeSource ?: return
        val current = _uiState.value
        if (sort == (current.pendingSort ?: current.sort) || sort !in CommentSort.supportedBy(source.platform)) return
        if (current.likingIds.isNotEmpty() || current.isSending) return
        commentRequests.advance()
        loadJob?.cancel()
        loadMoreJob?.cancel()
        cancelReplies()
        // 新排序成功前保留旧列表、游标和排序，失败时仍可继续浏览
        _uiState.value = current.copy(
            pendingSort = sort,
            replyThreads = emptyMap(),
            isLoadingMore = false,
            isRefreshing = false,
            isCheckingCache = false,
            error = null,
            loadMoreError = null
        )
        startLoad(source, 1, forceRefresh = true)
    }

    /**
     * 点赞 / 取消点赞一条评论, 一级评论与楼中楼共用同一入口。
     *
     * 只在成功态且没有其它在途请求时执行; 立刻把 id 加进 [CommentUiState.likingIds] 显示加载态,
     * 成功后把结果写回这条评论所有可能出现的位置, 失败只记录 [CommentUiState.likeError] 与错误码
     * (不清空列表); 来源切换后返回的过期结果整体丢弃。
     */
    fun toggleLike(commentId: String) {
        val source = activeSource ?: return
        val current = _uiState.value
        if (current.status != CommentListStatus.SUCCESS || current.isRefreshing || current.isCheckingCache || current.isSending ||
            current.isLoadingMore || current.pendingSort != null) return
        if (commentId in current.likingIds) return
        val comment = findComment(current, commentId) ?: return
        val request = commentRequests.capture()
        val liked = !comment.isLiked
        _uiState.update { it.copy(likingIds = it.likingIds + commentId, likeError = null, likeErrorCode = null) }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                repositoryFactory(source.platform).setLiked(source, commentId, liked)
                if (!isActive || !request.isCurrent) return@launch
                _uiState.update { state -> state.applyLikeResult(commentId, liked) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                if (isActive && request.isCurrent) {
                    val code = (error as? CommentApiException)?.code
                    NPLogger.w(TAG, "Comment like failed: platform=${source.platform}, code=$code, type=${error.javaClass.simpleName}")
                    _uiState.update { it.copy(likeError = toCommentError(error), likeErrorCode = code) }
                }
            } finally {
                if (request.isCurrent) {
                    likeJobs.remove(commentId)
                    _uiState.update { it.copy(likingIds = it.likingIds - commentId) }
                }
            }
        }
        likeJobs[commentId] = job
        job.start()
    }

    /**
     * 点赞目标可能是一级评论, 也可能是楼中楼 (一级评论自带的预览回复, 或展开后的回复列表),
     * 三者共用同一个 id 空间, 因此按「一级 -> 预览 -> 展开」顺序查找。
     */
    private fun findComment(state: CommentUiState, commentId: String): SongComment? =
        state.comments.find { it.id == commentId }
            ?: state.comments.asSequence().flatMap { it.previewReplies.asSequence() }
                .firstOrNull { it.id == commentId }
            ?: state.replyThreads.values.asSequence().flatMap { it.comments.asSequence() }
                .firstOrNull { it.id == commentId }

    /**
     * 把点赞结果写回所有可能出现这条评论的位置: 一级列表 / 预览回复 / 展开的楼中楼。
     */
    private fun CommentUiState.applyLikeResult(commentId: String, liked: Boolean): CommentUiState {
        val delta = if (liked) 1L else -1L

        /** 把点赞结果套用到本条评论: id 不匹配时原样返回, 匹配时翻转 [SongComment.isLiked] 并按 [liked] 增减点赞数 (不降到负数)。 */
        fun SongComment.applied(): SongComment = if (id != commentId) this else copy(
            isLiked = liked,
            likeCount = (likeCount + delta).coerceAtLeast(0L)
        )

        return copy(
            comments = comments.map { item ->
                when {
                    item.id == commentId -> item.applied()
                    item.previewReplies.any { it.id == commentId } ->
                        item.copy(previewReplies = item.previewReplies.map { it.applied() })
                    else -> item
                }
            },
            replyThreads = replyThreads.mapValues { (_, thread) ->
                if (thread.comments.none { it.id == commentId }) thread
                else thread.copy(comments = thread.comments.map { it.applied() })
            }
        )
    }

    /** 取消所有在途的点赞请求并清空记录 (切换来源 / 排序 / 关闭面板时调用)。 */
    private fun cancelLikes() {
        likeJobs.values.forEach { it.cancel() }
        likeJobs.clear()
    }

    /** 关闭点赞失败的提示, 只清错误状态, 已有的点赞结果与列表数据都不受影响。 */
    fun dismissLikeError() {
        _uiState.update { it.copy(likeError = null, likeErrorCode = null) }
    }

    /** 关闭列表加载失败的提示条: 只清 error, 已展示的旧数据继续留在界面上。 */
    fun dismissLoadError() {
        _uiState.update { it.copy(error = null) }
    }

    /** 首屏加载失败后重试 */
    fun retry() {
        val source = activeSource ?: return
        if (_uiState.value.isSending) return
        _uiState.update { it.copy(status = CommentListStatus.LOADING, error = null) }
        startLoad(source = source, page = 1, forceRefresh = true)
    }

    /** 下拉刷新: 重新拉取第 1 页并替换旧数据 */
    fun refresh() {
        val source = activeSource ?: return
        val current = _uiState.value
        if (current.isRefreshing || current.isCheckingCache || current.isLoadingMore || current.isSending || current.likingIds.isNotEmpty() ||
            current.pendingSort != null) return
        cancelReplies()
        _uiState.update { it.copy(isRefreshing = true, error = null, replyThreads = emptyMap()) }
        startLoad(source = source, page = 1, forceRefresh = true)
    }

    /** 触底加载下一页 */
    fun loadMore() {
        val source = activeSource ?: return
        val current = _uiState.value
        // 同一时刻只允许一个翻页请求 (§30/§67)
        if (current.isLoadingMore || current.isRefreshing || current.isCheckingCache || current.isSending || current.likingIds.isNotEmpty() ||
            current.pendingSort != null) return
        if (!current.hasMore) return
        if (current.status != CommentListStatus.SUCCESS) return
        if (current.page <= 0) return

        _uiState.update { it.copy(isLoadingMore = true, loadMoreError = null) }
        startLoad(
            source = source,
            page = current.page + 1,
            forceRefresh = false
        )
    }

    /**
     * 评论面板离开组合 / 关闭时调用: 取消所有在途请求 (首屏 / 翻页 / 点赞 / 楼中楼 / 发送) 并把状态复位。
     *
     * 列表回到 IDLE 并清空点赞记录与楼中楼展开状态, 使下次打开时重新读取当前账号的点赞状态;
     * 若关闭时正在发送, 把发送错误降级成网络错误提示, 避免把「发送中」留在界面上。
     */
    fun onSheetHidden() {
        commentRequests.advance()
        loadJob?.cancel()
        loadMoreJob?.cancel()
        cancelLikes()
        cancelReplies()
        sendJob?.cancel()
        // 重新打开时读取当前账号的点赞状态，匿名内容仍可复用仓库缓存
        _uiState.update {
            it.copy(
                status = CommentListStatus.IDLE,
                isRefreshing = false,
                isCheckingCache = false,
                isLoadingMore = false,
                likingIds = emptySet(),
                pendingSort = null,
                likeError = null,
                likeErrorCode = null,
                replyThreads = emptyMap(),
                isSending = false,
                sendError = if (it.isSending) CommentError.NETWORK else it.sendError,
                sendSucceeded = false
            )
        }
    }

    /** 更新评论输入框内容, 同时清掉上一次的发送错误; 发送进行中忽略输入, 避免与提交的内容竞争。 */
    fun updateDraft(content: String) {
        if (_uiState.value.isSending) return
        _uiState.update { it.copy(draft = content, sendError = null, sendErrorCode = null, sendSucceeded = false) }
    }

    /** 选择 / 取消回复目标 (传 null 表示发表一级评论), 同时清掉上一次的发送错误; 发送进行中忽略。 */
    fun replyTo(target: CommentReplyTarget?) {
        if (_uiState.value.isSending) return
        _uiState.update { it.copy(replyTarget = target, sendError = null, sendErrorCode = null, sendSucceeded = false) }
    }

    /**
     * 发送评论: 回复目标为 null 时发表一级评论, 否则作为楼中楼回复发出。
     *
     * 任一前置条件不满足就忽略: 已有在途请求、列表不在成功 / 空态、正文 trim 后为空, 或草稿长度
     * 超过平台上限。成功后清空草稿与回复目标, 一级评论按当前排序刷新 (不是最新排序时先切到
     * [CommentSort.NEWEST]), 回复则丢掉该楼缓存后重新加载第 1 页; 失败写入 [CommentUiState.sendError]
     * 与错误码并保留草稿。
     */
    fun sendComment() {
        val source = activeSource ?: return
        val current = _uiState.value
        val content = current.draft.trim()
        if (current.isSending || current.isRefreshing || current.isCheckingCache || current.isLoadingMore ||
            current.pendingSort != null || current.likingIds.isNotEmpty() ||
            current.status !in setOf(CommentListStatus.SUCCESS, CommentListStatus.EMPTY) ||
            content.isBlank() || current.draft.length > source.platform.commentLengthLimit()) return
        val target = current.replyTarget
        val request = commentRequests.capture()
        _uiState.update { it.copy(isSending = true, sendError = null, sendErrorCode = null, sendSucceeded = false) }
        sendJob = viewModelScope.launch {
            try {
                repositoryFactory(source.platform).sendComment(source, content, target)
                if (!isActive || !request.isCurrent) return@launch
                _uiState.update {
                    it.copy(isSending = false, draft = "", replyTarget = null, sendSucceeded = true)
                }
                if (target == null) {
                    if (_uiState.value.sort == CommentSort.NEWEST) refresh() else selectSort(CommentSort.NEWEST)
                } else {
                    replyJobs.remove(target.rootId)?.cancel()
                    _uiState.update { it.copy(replyThreads = it.replyThreads - target.rootId) }
                    loadReplies(target.rootId)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                // 异常消息可能带评论正文，只记类型和错误码
                NPLogger.w(TAG, "Comment send failed: platform=${source.platform}, code=${(error as? CommentApiException)?.code}, " +
                    "type=${error.javaClass.simpleName}")
                if (isActive && request.isCurrent) {
                    _uiState.update {
                        it.copy(isSending = false, sendError = toCommentError(error),
                            sendErrorCode = (error as? CommentApiException)?.code)
                    }
                }
            }
        }
    }

    /** 展开 / 收起某条评论的楼中楼: 首次展开会先按 [rootId] 拉取第一页回复 (见 [loadReplies]), 已有数据则只切换展开状态。 */
    fun toggleReplies(rootId: String) {
        val thread = _uiState.value.replyThreads[rootId]
        if (thread == null) {
            loadReplies(rootId)
        } else {
            _uiState.update { it.copy(replyThreads = it.replyThreads + (rootId to thread.copy(expanded = !thread.expanded))) }
        }
    }

    /**
     * 加载 [rootId] 这条一级评论楼中楼的下一页 (首次展开时即第 1 页)。
     *
     * 正在刷新 / 读缓存 / 切排序、列表不在成功态、[rootId] 不在当前列表中, 或该楼正在加载、已无下一页时
     * 直接忽略; 结果按 id 去重合并进对应楼层, 并用返回的 total 回写楼层的回复数; 失败只记录该楼的
     * 错误, 不影响主列表; 来源切换后返回的过期结果整体丢弃。
     */
    fun loadReplies(rootId: String) {
        val source = activeSource ?: return
        val current = _uiState.value
        if (current.isRefreshing || current.isCheckingCache || current.pendingSort != null || current.status != CommentListStatus.SUCCESS) return
        if (current.comments.none { it.id == rootId }) return
        val thread = current.replyThreads[rootId] ?: CommentReplyState()
        if (thread.loading || !thread.hasMore) return
        val request = commentRequests.capture()
        _uiState.update { it.copy(replyThreads = it.replyThreads + (rootId to thread.copy(loading = true, error = null))) }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = repositoryFactory(source.platform).loadReplies(
                    source, rootId, thread.page + 1, COMMENT_PAGE_SIZE, thread.nextCursor
                )
                if (!isActive || !request.isCurrent) return@launch
                val comments = mergeComments(thread.comments, result.comments)
                if (result.hasMore && comments.size == thread.comments.size) {
                    throw CommentApiException(0, CommentError.API, "Comment replies did not advance")
                }
                _uiState.update { state ->
                    val latest = state.replyThreads[rootId] ?: return@update state
                    state.copy(
                        comments = state.comments.map { comment ->
                            if (comment.id != rootId) comment else comment.copy(
                                replyCount = result.total ?: maxOf(comment.replyCount ?: 0L, comments.size.toLong())
                            )
                        },
                        replyThreads = state.replyThreads + (rootId to latest.copy(
                            comments = comments, page = result.page, hasMore = result.hasMore,
                            nextCursor = result.nextCursor, loading = false, error = null
                        ))
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                NPLogger.w(TAG, "Load comment replies failed: platform=${source.platform}, resourceId=${source.resourceId}, rootId=$rootId", error)
                if (isActive && request.isCurrent) {
                    _uiState.update { state ->
                        val latest = state.replyThreads[rootId] ?: return@update state
                        state.copy(replyThreads = state.replyThreads + (rootId to latest.copy(
                            loading = false, error = toCommentError(error)
                        )))
                    }
                }
            } finally {
                if (request.isCurrent && replyJobs[rootId] == coroutineContext[Job]) {
                    replyJobs.remove(rootId)
                }
            }
        }
        replyJobs[rootId] = job
        job.start()
    }

    /** 取消所有在途的楼中楼请求并清空记录 (切换来源 / 排序 / 刷新时调用)。 */
    private fun cancelReplies() {
        val jobs = replyJobs.values.toList()
        replyJobs.clear()
        jobs.forEach { it.cancel() }
    }

    /**
     * 按页码发起单次评论请求: 首页取消旧首屏任务并整体替换列表, 后续页取消旧翻页任务并按 id 去重合并, forceRefresh 透传给仓库。
     * 结果返回时若 source 已不是当前 activeSource 则整体丢弃过期结果; 首页失败置 ERROR, 后续页失败只置 loadMoreError。
     */
    private fun startLoad(
        source: CommentSource,
        page: Int,
        forceRefresh: Boolean,
        cacheFirst: Boolean = false
    ) {
        val repository = repositoryFactory(source.platform)
        val isFirstPage = page <= 1
        val sort = _uiState.value.pendingSort ?: _uiState.value.sort
        val cursor = if (isFirstPage) null else _uiState.value.nextCursor
        val request = commentRequests.capture()
        if (isFirstPage) {
            loadJob?.cancel()
        } else {
            loadMoreJob?.cancel()
        }

        val job = viewModelScope.launch {
            var cached: CommentPage? = null
            try {
                if (cacheFirst) {
                    cached = repository.cachedComments(source, COMMENT_PAGE_SIZE, sort)
                    if (!isActive || !request.isCurrent) return@launch
                    val snapshot = cached
                    _uiState.update { current ->
                        val comments = snapshot?.comments?.distinctBy { it.id }.orEmpty()
                        if (snapshot == null) current.copy(status = CommentListStatus.LOADING, isCheckingCache = false)
                        else current.copy(
                            status = if (snapshot.comments.isEmpty()) CommentListStatus.EMPTY else CommentListStatus.SUCCESS,
                            comments = comments,
                            page = snapshot.page,
                            hasMore = hasMoreComments(snapshot.hasMore, comments, snapshot.totalIncludingReplies),
                            total = snapshot.total,
                            totalIncludingReplies = snapshot.totalIncludingReplies,
                            nextCursor = snapshot.nextCursor
                        )
                    }
                }
                val result = repository.loadComments(
                    source = source,
                    page = page,
                    pageSize = COMMENT_PAGE_SIZE,
                    forceRefresh = forceRefresh || cached != null,
                    sort = sort,
                    cursor = cursor
                )
                // 歌曲已经切换, 丢弃过期结果 (§23/§24)
                if (!isActive || !request.isCurrent) return@launch

                if (cached != null && (cached.comments != result.comments || cached.total != result.total ||
                        cached.hasMore != result.hasMore)) {
                    _uiState.update { it.copy(isRefreshing = true) }
                    delay(CACHE_UPDATE_INDICATION_MS.milliseconds)
                    if (!isActive || !request.isCurrent) return@launch
                }

                _uiState.update { current ->
                    val comments = if (isFirstPage) {
                        result.comments.distinctBy { it.id }
                    } else {
                        mergeComments(current.comments, result.comments)
                    }
                    val totalIncludingReplies = if (isFirstPage) result.totalIncludingReplies
                        else result.totalIncludingReplies ?: current.totalIncludingReplies
                    current.copy(
                        status = if (comments.isEmpty()) {
                            CommentListStatus.EMPTY
                        } else {
                            CommentListStatus.SUCCESS
                        },
                        comments = comments,
                        sort = sort,
                        pendingSort = null,
                        page = result.page,
                        hasMore = hasMoreComments(result.hasMore, comments, totalIncludingReplies),
                        totalIncludingReplies = totalIncludingReplies,
                        nextCursor = result.nextCursor,
                        // 后续页可能拿到服务端的降级空载荷 (例如 B 站匿名请求第 2 页返回 page.count=0),
                        // 不能让它把首页拿到的总数覆盖成 0, 否则头部会从「共 N 条」掉到「共 0 条」(§32/§33)
                        total = if (isFirstPage) result.total else current.total ?: result.total,
                        isRefreshing = false,
                        isCheckingCache = false,
                        isLoadingMore = false,
                        error = null,
                        loadMoreError = null
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                // 协程已被取消 (切歌 / 刷新 / 面板关闭) 时绝不发布错误:
                // 一次正常的取消不能被渲染成「加载失败」
                if (!isActive) return@launch
                if (!request.isCurrent) return@launch
                val reason = toCommentError(error)
                // 只记录非敏感上下文 (§36)
                NPLogger.e(
                    TAG,
                    "加载评论失败: platform=${source.platform}, " +
                        "resourceId=${source.resourceId}, page=$page",
                    error
                )
                _uiState.update { current ->
                    if (isFirstPage) {
                        current.copy(
                            status = if (cached != null) current.status
                                else if (current.comments.isNotEmpty()) CommentListStatus.SUCCESS
                                else CommentListStatus.ERROR,
                            pendingSort = null,
                            isRefreshing = false,
                            isCheckingCache = false,
                            isLoadingMore = false,
                            error = if (cached == null) reason else null
                        )
                    } else {
                        current.copy(
                            isLoadingMore = false,
                            loadMoreError = reason
                        )
                    }
                }
            }
        }

        if (isFirstPage) {
            loadJob = job
        } else {
            loadMoreJob = job
        }
    }

    private companion object {
        const val TAG = "NERI-CommentVM"
        const val CACHE_UPDATE_INDICATION_MS = 350L
    }
}
