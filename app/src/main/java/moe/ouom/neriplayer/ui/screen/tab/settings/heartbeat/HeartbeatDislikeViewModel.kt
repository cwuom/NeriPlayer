package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.purgeExpiredEntries

/**
 * 「不喜欢名单」二级页的状态持有者。
 *
 * 职责边界：本类只管状态与动作，筛选、搜索、排序、失效判定全部委托给
 * [DislikeListFilter.kt] 与 [moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry]
 * 里的纯函数；展示文本的解析通过 [itemFactory] 注入，
 * 让本类不依赖曲库查询细节，测试时可传入固定实现。
 */
internal class HeartbeatDislikeViewModel(
    private val repository: DislikedSongRepository,
    private val itemFactory: DislikeItemFactory,
    /**
     * 条目元信息加载器：入参是待解析的 songId 集合，返回 id → 元信息。
     *
     * 默认 null 让既有测试按旧签名构造不被破坏；生产侧由 Route 注入
     * 走网易云批量详情接口的实现。
     */
    private val metadataLoader: (suspend (Set<Long>) -> Map<Long, CachedDislikeMetadata>)? = null,
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val filter = MutableStateFlow(DislikeFilter.ALL)
    private val kindFilter = MutableStateFlow(DislikeKindFilter.SONG)
    private val sort = MutableStateFlow(DEFAULT_SORT)
    private val selection = MutableStateFlow<Set<Pair<String, DislikeKind>>>(emptySet())
    private val defaultSuppress = MutableStateFlow(DEFAULT_SUPPRESS_FALLBACK)
    private val defaultBlockDaysState = MutableStateFlow(0)
    private val defaultPermanentState = MutableStateFlow(false)
    private val defaultSuppressEnabledState = MutableStateFlow(true)

    /** 元信息批次号：每拉完一批就自增，驱动 visibleItems 重新取工厂。 */
    private val metadataRevision = MutableStateFlow(0)

    /** 全局默认抑制次数，新标记的歌曲继承该值。 */
    val defaultSuppressCount: StateFlow<Int> = defaultSuppress.asStateFlow()

    /** 全局默认日期拉黑天数；0 表示新标记条目不默认带日期拉黑。 */
    val defaultBlockDays: StateFlow<Int> = defaultBlockDaysState.asStateFlow()

    /** 全局默认永久拉黑；为真时新标记条目直接永久拉黑。 */
    val defaultPermanent: StateFlow<Boolean> = defaultPermanentState.asStateFlow()

    /** 默认模板里「抑制次数」这一行是否启用。 */
    val defaultSuppressEnabled: StateFlow<Boolean> = defaultSuppressEnabledState.asStateFlow()

    /** 当前分类筛选，供工具条显示。 */
    val currentFilter: StateFlow<DislikeFilter> = filter.asStateFlow()

    /** 当前类型筛选（歌曲 / 歌手），供工具条显示。 */
    val currentKindFilter: StateFlow<DislikeKindFilter> = kindFilter.asStateFlow()

    /** 当前排序方式，供排序面板回显。 */
    val currentSort: StateFlow<DislikeSortOrder> = sort.asStateFlow()

    /** 当前搜索词。 */
    val currentQuery: StateFlow<String> = query.asStateFlow()

    /** 已选中的条目身份集合，用于多选操作条。 */
    val selectedKeys: StateFlow<Set<Pair<String, DislikeKind>>> = selection.asStateFlow()

    /**
     * 每分钟发一次当前时刻，驱动「日期拉黑」到期后的列表重算。
     *
     * WhileSubscribed 在页面退到后台后停掉上游，这个循环随之取消；
     * 放在 Default 而不是主线程，避免时间计算占 UI 线程。
     */
    private val nowTick: Flow<Long> = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(REMINDER_TICK_MS)
        }
    }.flowOn(Dispatchers.Default)

    /** 默认次数与当前时刻合成一个刷新信号，保证 combine 不超过 5 个上游。 */
    private val refreshSignal: Flow<Pair<Int, Long>> =
        combine(defaultSuppress, nowTick) { count, now -> count to now }

    /** 刷新信号与元信息批次合并，避免 combine 超过 5 个上游。 */
    private val listSignal: Flow<DislikeListSignal> =
        combine(refreshSignal, metadataRevision, kindFilter) { refresh, revision, kind ->
            DislikeListSignal(
                defaultSuppressCount = refresh.first,
                nowMs = refresh.second,
                metadataRevision = revision,
                kindFilter = kind,
            )
        }

    /** 当前筛选与搜索条件下应当展示的行。 */
    val visibleItems: StateFlow<List<DislikeListItem>> = combine(
        repository.entriesFlow,
        query,
        filter,
        sort,
        listSignal,
    ) { entries, currentQuery, currentFilter, currentSort, signal ->
        buildVisibleItems(
            items = entries.map { entry -> itemFactory.create(entry) },
            query = currentQuery,
            filter = currentFilter,
            kindFilter = signal.kindFilter,
            sort = currentSort,
            nowMs = signal.nowMs,
            defaultSuppressCount = signal.defaultSuppressCount,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MS), emptyList())

    init {
        viewModelScope.launch {
            defaultSuppress.value = repository.defaultSuppressCount()
            defaultBlockDaysState.value = repository.defaultBlockDays()
            defaultPermanentState.value = repository.defaultPermanent()
            defaultSuppressEnabledState.value = repository.defaultSuppressEnabled()
            // 打开页面时清一次失效满宽限期的条目。放在这里而不是播放链路：
            // 切歌路径已经够长，不该再背一次磁盘写入。
            purgeExpired()
            refreshMetadata()
        }
    }

    /**
     * 拉取名单里缺失的歌曲元信息。
     *
     * 只请求缓存里没有的 id：网易云批量详情接口一次可带多条，但重复请求没有意义。
     * 失败静默忽略——列表回退成身份键展示，不影响增删改等主流程。
     */
    fun refreshMetadata() {
        val loader = metadataLoader ?: return
        viewModelScope.launch {
            val missing = repository.snapshotEntries()
                .mapNotNull { it.songIdOrNull() }
                .toSet()
            if (missing.isEmpty()) return@launch
            val loaded = runCatching { loader(missing) }.getOrElse { return@launch }
            if (loaded.isEmpty()) return@launch
            metadataRevision.value += 1
        }
    }

    fun setQuery(value: String) {
        query.value = value
    }

    fun setFilter(value: DislikeFilter) {
        filter.value = value
        // 换分类时清空选择：跨分类保留选中会让「全选」语义变得难以解释
        selection.value = emptySet()
    }

    /** 切换条目类型筛选；同样清空选择，理由与分类切换一致。 */
    fun setKindFilter(value: DislikeKindFilter) {
        kindFilter.value = value
        selection.value = emptySet()
    }

    fun setSort(value: DislikeSortOrder) {
        sort.value = value
    }

    /** 切换单行选中状态；多选模式下由行组件调用。 */
    fun toggleSelection(key: String, kind: DislikeKind) {
        val identity = key to kind
        selection.value = selection.value.toMutableSet().apply {
            if (!add(identity)) remove(identity)
        }
    }

    /** 全选当前可见行；已全选时清空。 */
    fun toggleSelectAll() {
        val visible = visibleItems.value.mapTo(HashSet<Pair<String, DislikeKind>>()) {
            it.entry.key to it.entry.kind
        }
        selection.value = if (visible.isNotEmpty() && selection.value.containsAll(visible)) {
            emptySet()
        } else {
            visible
        }
    }

    /** 清空选择，退出多选模式时调用。 */
    fun clearSelection() {
        selection.value = emptySet()
    }

    /** 移出选中的条目；未选中任何条目时不做任何写入。 */
    fun removeSelected() {
        val refs = selection.value
        if (refs.isEmpty()) return
        viewModelScope.launch {
            repository.removeRefs(refs)
            selection.value = emptySet()
        }
    }

    /** 更新单条策略。 */
    fun updatePolicy(entry: DislikeEntry) {
        viewModelScope.launch {
            repository.upsert(entry)
        }
    }

    /**
     * 多选批量套用策略。
     *
     * 落库后清空选择：批量改完通常接着看结果，留着选中态容易误触下一次操作。
     */
    fun applyPolicyToSelected(suppressCount: Int?, blockDays: Int?, permanent: Boolean) {
        val refs = selection.value
        if (refs.isEmpty()) return
        viewModelScope.launch {
            repository.applyPolicy(refs, suppressCount, blockDays, permanent)
            selection.value = emptySet()
        }
    }

    /** 从名单里移除单条条目，供详情面板的「移出名单」使用。 */
    fun removeEntry(entry: DislikeEntry) {
        val identity = entry.key to entry.kind
        viewModelScope.launch {
            repository.removeRefs(listOf(identity))
            selection.value = selection.value - identity
        }
    }

    /**
     * 修改全局默认抑制次数。
     *
     * 受影响条目数由 [countEntriesExceedingSuppress] 在调整前预检，
     * 由调用方决定是否先弹确认；本方法只负责落盘。
     */
    fun setDefaultSuppressCount(count: Int) {
        val clamped = count.coerceIn(MIN_SUPPRESS_COUNT, MAX_SUPPRESS_COUNT)
        viewModelScope.launch {
            repository.setDefaultSuppressCount(clamped)
            defaultSuppress.value = repository.defaultSuppressCount()
        }
    }

    /** 设置全局默认日期拉黑天数；0 表示不启用。 */
    fun setDefaultBlockDays(days: Int) {
        val clamped = days.coerceIn(0, MAX_BLOCK_DAYS)
        viewModelScope.launch {
            repository.setDefaultBlockDays(clamped)
            defaultBlockDaysState.value = repository.defaultBlockDays()
        }
    }

    /** 设置默认模板的「抑制次数」开关；关闭后条目只按日期策略判定（「只日期」组合）。 */
    fun setDefaultSuppressEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setDefaultSuppressEnabled(enabled)
            defaultSuppressEnabledState.value = repository.defaultSuppressEnabled()
        }
    }

    /** 设置全局默认永久拉黑；勾选时清空日期模板，与互斥规则一致。 */
    fun setDefaultPermanent(enabled: Boolean) {
        viewModelScope.launch {
            repository.setDefaultPermanent(enabled)
            defaultPermanentState.value = repository.defaultPermanent()
            if (enabled && repository.defaultBlockDays() != 0) {
                repository.setDefaultBlockDays(0)
                defaultBlockDaysState.value = 0
            }
        }
    }

    /**
     * C3：统计调整默认值后会失效的条目数，供 UI 弹确认前预检。
     *
     * 必须用仓库全量条目：visibleItems 只含当前筛选/搜索下的可见行，
     * 在「失效」分类或搜索词下会漏掉绝大多数受影响的条目。
     */
    suspend fun countEntriesExceedingSuppress(newDefault: Int): Int =
        countEntriesExceedingSuppressIn(
            entries = repository.snapshotEntries(),
            newDefault = newDefault,
            nowMs = System.currentTimeMillis(),
        )

    /**
     * 自动清理：移除全部已失效且超出宽限期的条目。
     *
     * 失效清理与手动删除走同一条 [DislikedSongRepository.removeRefs]：
     * 仓库内部统一写删除墓碑，另一台设备不会把清理掉的条目并回来。
     */
    fun purgeExpired() {
        viewModelScope.launch {
            val entries = repository.snapshotEntries()
            if (entries.isEmpty()) return@launch
            val survivors = purgeExpiredEntries(
                entries = entries,
                nowMs = System.currentTimeMillis(),
                defaultSuppressCount = defaultSuppress.value,
            )
            if (survivors.size == entries.size) return@launch
            val survivorIds = survivors.mapTo(HashSet<Pair<String, DislikeKind>>()) { it.key to it.kind }
            val removedIds = entries
                .map { it.key to it.kind }
                .filterNot { it in survivorIds }
                .toSet()
            repository.removeRefs(removedIds)
            selection.value = selection.value - removedIds
        }
    }

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MS = 5_000L
        const val REMINDER_TICK_MS = 60_000L
        const val DEFAULT_SUPPRESS_FALLBACK = 2
        val DEFAULT_SORT = DislikeSortOrder(DislikeSortField.CREATED_TIME, descending = true)
    }
}

/**
 * 列表刷新信号：把默认次数、当前时刻、元信息批次与类型筛选打包成一个值。
 *
 * 为什么打包：`combine` 最多只有 5 个上游，而列表需要同时响应
 * 条目流、搜索词、分类、排序与上述四类信号，共 8 个来源。
 * 先把低频信号合成一个，再与高频的四个一起 combine，既不超过上限，
 * 也保证任一来源变化都会驱动列表重算。
 */
private data class DislikeListSignal(
    val defaultSuppressCount: Int,
    val nowMs: Long,
    val metadataRevision: Int,
    val kindFilter: DislikeKindFilter,
)

/** C3：在全量条目上统计降低默认值后会失效的条目数，供纯逻辑测试直接验证。 */
internal fun countEntriesExceedingSuppressIn(
    entries: List<DislikeEntry>,
    newDefault: Int,
    nowMs: Long,
): Int = entries.count { entry ->
    if (entry.permanent) return@count false
    if (entry.suppressCount != null) return@count false
    !entry.isBlockingAt(nowMs, newDefault)
}