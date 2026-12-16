package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportDraft
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.platform.playlistimport.enrich.ImportTrackMetadata
import moe.ouom.neriplayer.platform.playlistimport.enrich.applyImportEnrichment
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchResult
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.playlistimport.text.PlaylistImportMerger
import moe.ouom.neriplayer.platform.playlistimport.text.parsePlaylistImportText

private const val TAG = "PlaylistImportSession"
private const val METADATA_PARALLELISM = 2
private const val IMPORT_PARALLELISM = 3

private class MetadataTask(val candidateKey: String, val deferred: Deferred<ImportTrackMetadata?>)

private class ImportedSong(val song: SongItem, val source: ImportMatchSource)

/**
 * 一次剪贴板导入的全部状态：解析文本、展开链接、匹配音源、补齐封面歌词、写入歌单。
 *
 * 不依赖 Android，[scope] 结束时所有进行中的请求一并取消。
 */
internal class PlaylistImportSession(
    private val scope: CoroutineScope,
    private val ports: PlaylistImportPorts,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val parseDebounceMs: Long = 180L
) {
    private val _state = MutableStateFlow(PlaylistImportUiState())
    val state: StateFlow<PlaylistImportUiState> = _state

    private val _notices = MutableSharedFlow<PlaylistImportNotice>(extraBufferCapacity = 4)
    val notices: SharedFlow<PlaylistImportNotice> = _notices

    private var parseJob: Job? = null
    private var workJob: Job? = null

    /** 用户自己改过歌单名之后，不再用识别出来的名字覆盖 */
    private var nameEdited = false
    private val metadataTasks = ConcurrentHashMap<Int, MetadataTask>()
    private val metadataGate = Semaphore(METADATA_PARALLELISM)

    fun setText(text: String) {
        if (!editInput()) return
        _state.update {
            it.copy(text = text, parsing = text.isNotBlank(), firstLineIsSong = it.firstLineIsSong && it.text == text)
        }
        scheduleParse(debounce = true)
    }

    fun setOrder(order: PlaylistImportOrder) {
        if (!editInput()) return
        _state.update { it.copy(order = order, parsing = it.text.isNotBlank()) }
        scheduleParse(debounce = false)
    }

    /** 第一行被猜成歌单名时，用户可以改判成一首歌（或者改回去） */
    fun setFirstLineIsSong(isSong: Boolean) {
        if (!editInput()) return
        _state.update { it.copy(firstLineIsSong = isSong, parsing = it.text.isNotBlank()) }
        scheduleParse(debounce = false)
    }

    /**
     * 只有还在粘贴页才能改输入。刚点了「开始匹配」、文本还在解析的那一瞬间又改了输入，
     * 就把那次开始作废：联网只能用用户点下按钮时看到的那份内容。
     */
    private fun editInput(): Boolean {
        if (_state.value.stage != PlaylistImportStage.INPUT) return false
        workJob?.cancel()
        return true
    }

    fun setPlaylistName(name: String) {
        nameEdited = true
        _state.update { it.withPlaylistName(name) }
    }

    fun setFetchLyrics(enabled: Boolean) = _state.update { it.copy(fetchLyrics = enabled) }

    fun setFilter(filter: PlaylistImportFilter) = _state.update { it.copy(filter = filter) }

    fun setIncluded(index: Int, included: Boolean) = updateRow(index) { row ->
        row.copy(included = included && row.selected != null)
    }

    /** 批量勾选当前筛选下的歌曲；没有匹配结果的勾不上 */
    fun setAllIncluded(included: Boolean) = _state.update { current ->
        current.copy(
            rows = current.rows.map { row ->
                if (row.matches(current.filter) && row.selected != null) row.copy(included = included) else row
            }
        )
    }

    /** 换一个候选；传 null 表示这首不导入 */
    fun selectCandidate(index: Int, candidateKey: String?) {
        val row = _state.value.rows.getOrNull(index) ?: return
        val candidate = row.candidates.firstOrNull { it.key == candidateKey }
        if (candidate == null) {
            updateRow(index) { it.copy(included = false) }
            return
        }
        val changed = row.selected?.key != candidate.key
        updateRow(index) {
            it.copy(selected = candidate, included = true, metadata = if (changed) null else it.metadata)
        }
        if (changed) requestMetadata(index, row.entry, candidate)
    }

    fun startMatching() {
        val snapshot = _state.value
        if (!snapshot.canStart || workJob?.isActive == true) return
        parseJob?.cancel()
        workJob = scope.launch {
            // 不等后台那次解析，直接解析按下按钮时的这份文本；期间输入再变会取消这次开始（见 editInput）
            val draft = withContext(workDispatcher) { snapshot.parseText() }
            _state.update { it.withDraft(draft) }
            if (draft.isEmpty) {
                _notices.tryEmit(PlaylistImportNotice.NOTHING_FOUND)
                return@launch
            }
            val entries = resolveLinks(draft)
            if (entries.isEmpty()) {
                _state.update { it.copy(stage = PlaylistImportStage.INPUT) }
                _notices.tryEmit(
                    if (draft.links.isEmpty()) PlaylistImportNotice.NOTHING_FOUND else PlaylistImportNotice.LINKS_FAILED
                )
                return@launch
            }
            runMatching(entries)
        }
    }

    /** 匹配到一半不想等了：已经有结果的照常核对，剩下的算作未匹配 */
    fun stopMatching() {
        if (_state.value.stage != PlaylistImportStage.MATCHING) return
        workJob?.cancel()
        _state.update { current ->
            current.copy(
                stage = PlaylistImportStage.REVIEW,
                rows = current.rows.map { if (it.pending) it.copy(pending = false) else it }
            )
        }
    }

    /** 回到粘贴页，文本保留 */
    fun backToInput() {
        if (_state.value.committing) return
        workJob?.cancel()
        cancelMetadataTasks()
        _state.update {
            it.copy(
                stage = PlaylistImportStage.INPUT,
                rows = emptyList(),
                progress = PlaylistImportProgress(),
                filter = PlaylistImportFilter.ALL,
                failedLinkCount = 0,
                missingRemoteCount = 0,
                truncatedLinkCount = 0,
                neteaseUnavailableCount = 0,
                result = null
            )
        }
    }

    /** 补封面歌词的阶段可以取消；一旦开始往歌单里写就只能等它写完 */
    fun cancelImport() {
        val current = _state.value
        if (current.stage != PlaylistImportStage.IMPORTING || current.committing) return
        workJob?.cancel()
        _state.update { it.copy(stage = PlaylistImportStage.REVIEW) }
    }

    /** 导入完成后清空，准备导下一张歌单 */
    fun reset() {
        if (_state.value.committing) return
        parseJob?.cancel()
        workJob?.cancel()
        cancelMetadataTasks()
        nameEdited = false
        _state.value = PlaylistImportUiState(fetchLyrics = _state.value.fetchLyrics)
    }

    fun confirmImport() {
        val snapshot = _state.value
        if (snapshot.stage != PlaylistImportStage.REVIEW || workJob?.isActive == true) return
        val rows = snapshot.rows.filter { it.willImport }
        if (rows.isEmpty()) {
            _notices.tryEmit(PlaylistImportNotice.NOTHING_SELECTED)
            return
        }
        val name = snapshot.playlistName.trim()
            .ifBlank { ports.defaultPlaylistName() }
            .take(ports.maxPlaylistNameLength)
        if (ports.isReservedPlaylistName(name)) {
            _notices.tryEmit(PlaylistImportNotice.NAME_RESERVED)
            return
        }
        workJob = scope.launch {
            _state.update {
                it.withPlaylistName(name).copy(
                    stage = PlaylistImportStage.IMPORTING,
                    progress = PlaylistImportProgress(0, rows.size)
                )
            }
            try {
                val songs = withContext(workDispatcher) { buildSongs(rows, snapshot.fetchLyrics) }
                // 写入不可取消：歌单已经改了却退回核对页，用户分不清到底写没写进去
                _state.update { it.copy(committing = true) }
                val result = withContext(NonCancellable) { save(name, songs) }
                _state.update { it.copy(stage = PlaylistImportStage.DONE, result = result, committing = false) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                NPLogger.e(TAG, "import failed: ${error.message}", error)
                _state.update { it.copy(stage = PlaylistImportStage.REVIEW, committing = false) }
                _notices.tryEmit(PlaylistImportNotice.SAVE_FAILED)
            }
        }
    }

    private fun scheduleParse(debounce: Boolean) {
        parseJob?.cancel()
        parseJob = scope.launch {
            if (debounce) delay(parseDebounceMs)
            val snapshot = _state.value
            val draft = withContext(workDispatcher) { snapshot.parseText() }
            _state.update { current -> if (current.hasSameInputAs(snapshot)) current.withDraft(draft) else current }
        }
    }

    private fun PlaylistImportUiState.parseText(): PlaylistImportDraft {
        return parsePlaylistImportText(text, order, firstLineIsSong)
    }

    private fun PlaylistImportUiState.hasSameInputAs(other: PlaylistImportUiState): Boolean {
        return text == other.text && order == other.order && firstLineIsSong == other.firstLineIsSong
    }

    private fun PlaylistImportUiState.withDraft(draft: PlaylistImportDraft): PlaylistImportUiState {
        val named = if (nameEdited) this else withPlaylistName(draft.name.orEmpty())
        return named.copy(draft = draft, parsing = false)
    }

    private suspend fun resolveLinks(draft: PlaylistImportDraft): List<PlaylistImportEntry> {
        if (draft.links.isEmpty()) return draft.entries
        _state.update {
            it.copy(stage = PlaylistImportStage.RESOLVING, progress = PlaylistImportProgress(0, draft.links.size))
        }
        val merger = PlaylistImportMerger(draft.entries)
        var failed = 0
        var missing = 0
        var remoteName = ""
        draft.links.forEachIndexed { index, link ->
            try {
                val playlist = withContext(workDispatcher) { ports.resolveLink(link) }
                merger.add(playlist.entries)
                missing += playlist.missingCount
                if (remoteName.isBlank()) remoteName = playlist.name
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                NPLogger.w(TAG, "link failed: ${error.message}")
                failed++
            }
            _state.update { it.copy(progress = PlaylistImportProgress(index + 1, draft.links.size)) }
        }
        _state.update { current ->
            val named = if (nameEdited || current.playlistName.isNotBlank()) current else current.withPlaylistName(remoteName)
            named.copy(
                failedLinkCount = failed,
                missingRemoteCount = missing,
                truncatedLinkCount = merger.truncatedCount
            )
        }
        return merger.entries
    }

    private suspend fun runMatching(entries: List<PlaylistImportEntry>) {
        cancelMetadataTasks()
        _state.update {
            it.copy(
                stage = PlaylistImportStage.MATCHING,
                rows = entries.mapIndexed { index, entry -> PlaylistImportRow(index, entry) },
                progress = PlaylistImportProgress(0, entries.size),
                filter = PlaylistImportFilter.ALL,
                neteaseUnavailableCount = 0
            )
        }
        withContext(workDispatcher) { ports.match(entries, ::onMatchResult) }
        _state.update { it.copy(stage = PlaylistImportStage.REVIEW) }
    }

    private fun onMatchResult(index: Int, result: ImportMatchResult) {
        _state.update { current ->
            val row = current.rows.getOrNull(index) ?: return@update current
            val rows = current.rows.toMutableList()
            rows[index] = row.copy(
                entry = result.entry,
                pending = false,
                candidates = result.candidates,
                selected = result.best,
                included = result.selectedByDefault
            )
            current.copy(
                rows = rows,
                progress = current.progress.copy(done = current.progress.done + 1),
                neteaseUnavailableCount = current.neteaseUnavailableCount + if (result.neteaseUnavailable) 1 else 0
            )
        }
        result.best?.let { requestMetadata(index, result.entry, it) }
    }

    /** 封面和规范歌名在后台慢慢补，补到一首界面上就换一首 */
    private fun requestMetadata(index: Int, entry: PlaylistImportEntry, candidate: ImportMatchCandidate) {
        val deferred = scope.async(workDispatcher) {
            val metadata = metadataGate.withPermit { findMetadataSafely(entry, candidate) }
            if (metadata != null) {
                updateRow(index) { row -> if (row.selected?.key == candidate.key) row.copy(metadata = metadata) else row }
            }
            metadata
        }
        metadataTasks.put(index, MetadataTask(candidate.key, deferred))?.deferred?.cancel()
    }

    private suspend fun findMetadataSafely(
        entry: PlaylistImportEntry,
        candidate: ImportMatchCandidate
    ): ImportTrackMetadata? {
        return try {
            ports.findMetadata(entry, candidate)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(TAG, "metadata failed: ${error.message}")
            null
        }
    }

    private suspend fun buildSongs(rows: List<PlaylistImportRow>, fetchLyrics: Boolean): List<ImportedSong> {
        val gate = Semaphore(IMPORT_PARALLELISM)
        return coroutineScope {
            rows.map { row -> async { gate.withPermit { buildSong(row, fetchLyrics) } } }.awaitAll()
        }.filterNotNull()
    }

    private suspend fun buildSong(row: PlaylistImportRow, fetchLyrics: Boolean): ImportedSong? {
        val candidate = row.selected ?: return null
        val metadata = awaitMetadata(row, candidate)
        val lyrics = if (!fetchLyrics) null else try {
            ports.findLyrics(row.entry, candidate, metadata)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(TAG, "lyrics failed: ${error.message}")
            null
        }
        _state.update { it.copy(progress = it.progress.copy(done = it.progress.done + 1)) }
        return ImportedSong(
            song = applyImportEnrichment(candidate.song, metadata, lyrics),
            source = candidate.source
        )
    }

    /** 后台那次查询还在跑就等它，不重复发请求 */
    private suspend fun awaitMetadata(row: PlaylistImportRow, candidate: ImportMatchCandidate): ImportTrackMetadata? {
        row.metadata?.let { return it }
        val task = metadataTasks[row.index]?.takeIf { it.candidateKey == candidate.key }
            ?: return findMetadataSafely(row.entry, candidate)
        return try {
            task.deferred.await()
        } catch (cancellation: CancellationException) {
            // 被取消的是那次后台查询而不是这次导入时，自己再查一遍
            if (!task.deferred.isCancelled) throw cancellation
            findMetadataSafely(row.entry, candidate)
        }
    }

    private suspend fun save(name: String, songs: List<ImportedSong>): PlaylistImportResult {
        val outcome = ports.savePlaylist(name, songs.map { it.song })
        val sources = songs.associate { it.song.identity() to it.source }
        // 歌单里原本就有的歌不会被改动，来源和歌词都只数真正新增的，各项才对得上
        val addedSources = outcome.addedSongs.map { sources[it.identity()] }
        return PlaylistImportResult(
            playlistId = outcome.playlistId,
            playlistName = outcome.playlistName,
            appended = outcome.appended,
            requestedCount = songs.size,
            addedCount = outcome.addedSongs.size,
            neteaseCount = addedSources.count { it == ImportMatchSource.NETEASE },
            bilibiliCount = addedSources.count { it == ImportMatchSource.BILIBILI },
            lyricCount = outcome.addedSongs.count { !it.matchedLyric.isNullOrBlank() }
        )
    }

    private fun PlaylistImportUiState.withPlaylistName(name: String): PlaylistImportUiState {
        val limited = name.take(ports.maxPlaylistNameLength)
        val target = limited.trim()
        return copy(
            playlistName = limited,
            appendsToExisting = target.isNotEmpty() && ports.findPlaylistIdByName(target) != null
        )
    }

    private fun updateRow(index: Int, transform: (PlaylistImportRow) -> PlaylistImportRow) {
        _state.update { current ->
            val row = current.rows.getOrNull(index) ?: return@update current
            val updated = transform(row)
            if (updated == row) return@update current
            current.copy(rows = current.rows.toMutableList().also { it[index] = updated })
        }
    }

    private fun cancelMetadataTasks() {
        metadataTasks.values.forEach { it.deferred.cancel() }
        metadataTasks.clear()
    }
}
