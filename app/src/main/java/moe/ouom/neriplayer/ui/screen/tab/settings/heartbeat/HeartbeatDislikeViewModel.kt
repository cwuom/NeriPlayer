package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.model.heartbeat.DislikeDisplay
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate

/** 管理页一次渲染需要的全部状态，合成一份是为了让概览、列表和选择永远出自同一帧数据。 */
internal data class HeartbeatDislikeUiState(
    val loaded: Boolean = false,
    val overview: DislikeOverview = DislikeOverview(),
    val items: List<DislikeListItem> = emptyList(),
    val controls: DislikeListControls = DislikeListControls(),
    val selection: Set<DislikeRef> = emptySet(),
    val defaultTemplate: DislikePolicyTemplate = DislikePolicyTemplate.DEFAULT,
    val nowMs: Long = 0L,
) {
    val allVisibleSelected: Boolean
        get() = items.isNotEmpty() && items.all { it.entry.ref in selection }

    fun itemOf(ref: DislikeRef): DislikeListItem? = items.firstOrNull { it.entry.ref == ref }
}

internal data class DislikeListControls(
    val query: String = "",
    val status: DislikeStatus? = null,
    val kind: DislikeKindFilter = DislikeKindFilter.ALL,
    val sort: DislikeSortOrder = DislikeSortOrder.RECENT,
) {
    /** 搜索和筛选只属于这一次浏览，排序是偏好，留到下次。 */
    fun clearedFilters() = DislikeListControls(sort = sort)
}

/**
 * 「不喜欢名单」管理页的状态持有者。
 *
 * 只负责状态与动作：筛选、排序、失效判定是 DislikeListFilter.kt 里的纯函数，
 * 策略落盘与墓碑由 [DislikedSongRepository] 负责，本类不复制任何一条规则。
 */
internal class HeartbeatDislikeViewModel(
    private val repository: DislikedSongRepository,
    /** 按网易云歌曲 id 批量取歌名、歌手和封面；返回空表示这一批拿不到，调用方就此停手。 */
    private val metadataLoader: (suspend (List<Long>) -> Map<Long, DislikeDisplay>)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val controls = MutableStateFlow(DislikeListControls())
    private val selection = MutableStateFlow<Set<DislikeRef>>(emptySet())

    /** 每分钟一拍，让「还剩几天」和到期失效不用重进页面也能刷新。 */
    private val refreshTick: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(TICK_MS)
        }
    }

    // 条目被同步或别处删掉时，同时从选择里拿掉；否则同一条目回来后会不经点击就被重新选中
    private val entries = repository.entriesFlow.onEach { list ->
        val refs = list.mapTo(HashSet()) { it.ref }
        selection.update { current -> if (refs.containsAll(current)) current else current.filterTo(HashSet()) { it in refs } }
    }

    val uiState: StateFlow<HeartbeatDislikeUiState> = dislikeUiStateFlow(
        entries, repository.defaultTemplateFlow, controls, selection, refreshTick, clock,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MS), HeartbeatDislikeUiState())

    fun setQuery(value: String) {
        controls.value = controls.value.copy(query = value)
    }

    /** 再点一次当前分组等于取消筛选，概览卡上的图例因此可以直接当开关用。 */
    fun toggleStatusFilter(value: DislikeStatus) {
        val current = controls.value
        controls.value = current.copy(status = value.takeUnless { current.status == it })
        selection.value = emptySet()
    }

    fun setKindFilter(value: DislikeKindFilter) {
        controls.value = controls.value.copy(kind = value)
        // 换分类时清空选择：跨分类保留选中会让「全选」难以解释
        selection.value = emptySet()
    }

    fun setSort(value: DislikeSortOrder) {
        controls.value = controls.value.copy(sort = value)
    }

    fun toggleSelection(ref: DislikeRef) {
        val current = selection.value
        selection.value = if (ref in current) current - ref else current + ref
    }

    fun toggleSelectAll() {
        val state = uiState.value
        selection.value = if (state.allVisibleSelected) emptySet() else state.items.mapTo(HashSet()) { it.entry.ref }
    }

    fun clearSelection() {
        selection.value = emptySet()
    }

    fun removeSelected() {
        val refs = selection.value
        if (refs.isEmpty()) return
        viewModelScope.launch {
            repository.removeRefs(refs)
            selection.value = emptySet()
        }
    }

    fun applyToSelected(template: DislikePolicyTemplate) {
        val refs = selection.value
        if (refs.isEmpty()) return
        viewModelScope.launch {
            repository.applyPolicy(refs, template)
            selection.value = emptySet()
        }
    }

    fun applyTo(ref: DislikeRef, template: DislikePolicyTemplate) {
        viewModelScope.launch { repository.applyPolicy(listOf(ref), template) }
    }

    fun remove(ref: DislikeRef) {
        viewModelScope.launch {
            repository.removeRefs(listOf(ref))
            selection.value = selection.value - ref
        }
    }

    /** 离开管理页时清掉搜索词、状态筛选和选择；排序是偏好，保留。 */
    fun onPageHidden() {
        controls.update { it.clearedFilters() }
        selection.value = emptySet()
    }

    fun setDefaultTemplate(template: DislikePolicyTemplate) {
        viewModelScope.launch { repository.setDefaultTemplate(template) }
    }

    /**
     * 页面出现时调用：清掉失效满宽限期的条目，再补拉缺名字或封面的歌曲信息。
     *
     * 是挂起函数而不是在 viewModelScope 里发起：由管理页状态的 LaunchedEffect 调用，
     * 用户离开页面时网络请求随之取消，不会在后台把整份名单挨个请求一遍。
     */
    suspend fun onPageShown() {
        repository.purgeExpired(clock())
        fillMissingDisplay()
    }

    private suspend fun fillMissingDisplay() {
        val loader = metadataLoader ?: return
        val missing = repository.snapshotEntries()
            .filter { it.needsDisplayRefresh() }
            .mapNotNull { entry -> entry.neteaseSongIdOrNull()?.let { it to entry.ref } }
        for (batch in missing.chunked(METADATA_BATCH_SIZE)) {
            val loaded = runCatching { loader(batch.map { it.first }) }.getOrDefault(emptyMap())
            // 一批都拿不到多半是没网、限流或接口变了，后面的批次也不会更好，及早停手
            if (loaded.isEmpty()) return
            repository.updateDisplay(
                batch.mapNotNull { (id, ref) -> loaded[id]?.let { ref to it } }.toMap(),
            )
        }
    }

    private companion object {
        const val SUBSCRIPTION_TIMEOUT_MS = 5_000L
        const val TICK_MS = 60_000L
        const val METADATA_BATCH_SIZE = 50
    }
}

/**
 * 合成界面状态。时间在每次合成时现取，[refreshTick] 只负责触发：
 * 沿用上一拍的时间，刚保存的「30 天」会因为向上取整显示成 31 天。
 */
internal fun dislikeUiStateFlow(
    entries: Flow<List<DislikeEntry>>,
    template: Flow<DislikePolicyTemplate>,
    controls: Flow<DislikeListControls>,
    selection: Flow<Set<DislikeRef>>,
    refreshTick: Flow<Unit>,
    clock: () -> Long,
): Flow<HeartbeatDislikeUiState> =
    combine(entries, template, controls, selection, refreshTick) { list, default, current, selected, _ ->
        buildUiState(list, default, current, selected, clock())
    }

internal fun buildUiState(
    entries: List<DislikeEntry>,
    template: DislikePolicyTemplate,
    controls: DislikeListControls,
    selection: Set<DislikeRef>,
    nowMs: Long,
): HeartbeatDislikeUiState {
    val all = entries.map { it.toListItem(nowMs) }
    val visible = buildVisibleItems(all, controls.query, controls.status, controls.kind, controls.sort)
    val existing = all.mapTo(HashSet()) { it.entry.ref }
    return HeartbeatDislikeUiState(
        loaded = true,
        overview = buildOverview(all, controls.kind),
        items = visible,
        controls = controls,
        // 条目被别处删掉（同步、自动清理）后，选择里不能留着幽灵引用
        selection = selection.filterTo(HashSet()) { it in existing },
        defaultTemplate = template,
        nowMs = nowMs,
    )
}

/** 只有网易云歌曲能按 id 补信息；名字和封面都齐了就不再请求。 */
internal fun DislikeEntry.needsDisplayRefresh(): Boolean =
    kind == DislikeKind.SONG && (title.isNullOrBlank() || coverUrl.isNullOrBlank())

internal fun DislikeEntry.neteaseSongIdOrNull(): Long? {
    if (kind != DislikeKind.SONG || !key.startsWith(NETEASE_SONG_KEY_PREFIX)) return null
    return key.removePrefix(NETEASE_SONG_KEY_PREFIX).toLongOrNull()?.takeIf { it > 0L }
}

private const val NETEASE_SONG_KEY_PREFIX = "netease:"
