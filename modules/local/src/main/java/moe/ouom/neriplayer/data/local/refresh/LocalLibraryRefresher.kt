package moe.ouom.neriplayer.data.local.refresh

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportScanIds
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportScanner
import moe.ouom.neriplayer.data.local.audioimport.ScannedSongSelection
import moe.ouom.neriplayer.data.local.audioimport.hydrateScannedSongRawIdentity
import moe.ouom.neriplayer.data.local.library.isDirectoryInside
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.SongMetadataUpdate
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult

data class LocalLibraryRefreshResult(
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0
)

internal fun interface LocalLibrarySourceScan {
    suspend fun scan(treeUri: String?, selection: ScannedSongSelection): LocalAudioImportResult
}

/** 重新扫描用户扫描过的来源，把文件的增减同步到「本地文件」歌单；只改歌单，不碰文件本身 */
class LocalLibraryRefresher internal constructor(
    private val context: Context,
    private val playlists: () -> LocalPlaylistRepository,
    private val store: LocalLibraryRefreshStore,
    private val storage: LocalLibraryStorage,
    private val sourceScan: LocalLibrarySourceScan,
    private val isManagedDownload: (SongItem) -> Boolean,
    private val missingRecheckDelay: Duration = MISSING_RECHECK_DELAY
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        playlists = { LocalPlaylistRepository.getInstance(context.applicationContext) },
        store = LocalLibraryRefreshStore(File(context.applicationContext.filesDir, STORE_FILE_NAME)),
        storage = AndroidLocalLibraryStorage(context.applicationContext),
        sourceScan = LocalLibrarySourceScan { treeUri, selection ->
            LocalAudioImportScanner(scanIds).scanSelectedSongs(context.applicationContext, treeUri?.toUri(), selection)
        },
        isManagedDownload = { song ->
            LocalMediaHostAccess.downloads.isLikelyManagedDownloadSong(context.applicationContext, song)
        }
    )

    private val refreshMutex = Mutex()

    /** 歌单和扫描记录一起提交时持有；单独一把锁，手动导入才不必等整轮扫描结束 */
    private val recordMutex = Mutex()

    /** 已有本地歌曲、但还没有扫描记录的旧版本用户，借一次手动扫描补上记录 */
    suspend fun recordScan(folderUri: Uri?, songs: List<SongItem>) {
        withContext(Dispatchers.IO) {
            commit { state ->
                if (state.sources.isEmpty() && containsLibrarySong(songs)) {
                    store.write(state.withScannedSongs(folderUri, songs))
                }
            }
        }
    }

    /**
     * 导入一次手动扫描的 [selected]，之后的自动刷新只补充新出现的文件。
     *
     * 没勾选的歌曲先记下来，记不下来就不导入，否则它们会在下次刷新时被加进歌单；
     * 勾选的歌曲导入成功后才记录，导入失败时下次刷新还能补上。
     */
    suspend fun importScan(
        folderUri: Uri?,
        scanned: List<SongItem>,
        selected: List<SongItem>,
        import: suspend () -> LocalPlaylistSongAddResult
    ): LocalPlaylistSongAddResult = withContext(Dispatchers.IO) {
        commit { state ->
            val selectedKeys = selected.flatMapTo(HashSet(), ::libraryKeysOf)
            val leftOut = scanned.filter { song -> libraryKeysOf(song).none(selectedKeys::contains) }
            store.write(state.withScannedSongs(folderUri, leftOut))
            val result = import()
            try {
                store.write(
                    store.read().withScannedSongs(folderUri, scanned).withFoldersAddedBack(selected, folderUri?.toString())
                )
            } catch (error: Exception) {
                // 歌曲已经在歌单里，下次刷新会补上记录
                NPLogger.w(TAG, "记录本地音乐扫描失败: ${error.message}")
            }
            result
        }
    }

    /**
     * 不再自动扫描 [directory]：停掉它和它下面授权过的文件夹，其他来源在里面扫到新文件也不加进来
     *
     * 返回的函数用来撤销
     */
    internal suspend fun forgetFolder(directory: String): suspend () -> Unit = withContext(Dispatchers.IO) {
        commit { state ->
            val stopped = state.sources.filterTo(LinkedHashSet()) { source ->
                source.directory?.let { isDirectoryInside(it, directory) } == true
            }
            store.write(state.withoutSources(stopped).withRemovedFolder(directory))
            suspend { resumeFolder(directory, stopped, state.removedFolders) }
        }
    }

    private suspend fun resumeFolder(directory: String, stopped: Set<LocalLibrarySource>, removedBefore: Set<String>) {
        withContext(Dispatchers.IO) {
            commit { state ->
                val nested = removedBefore.filter { isDirectoryInside(it, directory) }
                val resumed = state.copy(removedFolders = state.removedFolders - directory + nested)
                store.write(stopped.fold(resumed, LocalLibraryRefreshState::withSource))
            }
        }
    }

    private fun LocalLibraryRefreshState.withScannedSongs(folderUri: Uri?, songs: List<SongItem>): LocalLibraryRefreshState {
        val treeUri = folderUri?.toString()
        // 见过的文件沿用原来的修改时间，改动过的标签由下一次刷新重新读取
        return withSource(LocalLibrarySource(treeUri, libraryFilesOf(songs) + filesOf(treeUri)))
            .copy(volumes = volumes + storage.mountedVolumes())
    }

    suspend fun refresh(): LocalLibraryRefreshResult = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            val snapshot = LocalLibraryRefreshSnapshot(store)
            val (sources, unavailable) = recordMutex.withLock { snapshot.read() }.sources.partition(::isReadable)
            if (sources.isEmpty()) return@withLock LocalLibraryRefreshResult()
            val repository = playlists()
            if (!repository.awaitInitialized()) return@withLock LocalLibraryRefreshResult()
            val mediaStore = LocalLibraryMediaStoreRefresh(repository, storage)
            val probe = LocalLibraryFileProbe(storage, knownVolumes = rememberMountedVolumes(snapshot))
            val seen = unavailable.flatMapTo(HashSet()) { it.files.keys }
            var result = LocalLibraryRefreshResult()
            var completed = false
            for (source in sources) {
                val changes = refreshSource(source, probe, seen, snapshot, mediaStore)
                if (changes == null) {
                    // 扫描失败时沿用这个来源的旧清单，不影响其他来源确认删除
                    seen += source.files.keys
                    continue
                }
                completed = true
                result = result.copy(added = result.added + changes.added, updated = result.updated + changes.updated)
            }
            if (!completed) return@withLock result
            result.copy(removed = removeMissingEntries(seen, probe)).also { refreshed ->
                if (refreshed != LocalLibraryRefreshResult()) NPLogger.i(TAG, "本地音乐自动刷新: $refreshed")
            }
        }
    }

    private fun isReadable(source: LocalLibrarySource): Boolean =
        source.treeUri?.let(storage::canReadTree) ?: storage.canReadAudio()

    private suspend fun rememberMountedVolumes(snapshot: LocalLibraryRefreshSnapshot): Set<String> = commit(snapshot) { state ->
        val volumes = state.volumes + storage.mountedVolumes()
        if (volumes != state.volumes) snapshot.write(state.copy(volumes = volumes))
        volumes
    }

    /**
     * 歌单和扫描记录必须一起落盘：中途取消会留下「已加入歌单但没有记录」的歌曲，
     * 用户移除后又会被当成新增。
     */
    private suspend fun <T> commit(
        snapshot: LocalLibraryRefreshSnapshot? = null,
        block: suspend (LocalLibraryRefreshState) -> T
    ): T = recordMutex.withLock {
        withContext(NonCancellable) { block(snapshot?.read() ?: store.read()) }
    }

    /** 扫描或写入失败时返回空，这个来源保留原来的记录，下次再试 */
    private suspend fun refreshSource(
        source: LocalLibrarySource,
        probe: LocalLibraryFileProbe,
        seen: MutableSet<String>,
        snapshot: LocalLibraryRefreshSnapshot,
        mediaStore: LocalLibraryMediaStoreRefresh
    ): LocalLibraryRefreshResult? = try {
        val treeUri = source.treeUri
        val observer = recordMutex.withLock { snapshot.observer(treeUri) }
        val candidates = HashMap<String, SongItem>()
        val scanned = sourceScan.scan(treeUri) { songs ->
            candidates.putAll(mediaStore.candidates(songs))
            observer.select(songs)
        }
        if (scanned.completed && isReadable(source)) {
            if (scanned.failedCount > 0) seen += source.files.keys
            seen += observer.files.keys
            val replacements = mediaStore.readable(candidates)
            val repaired = if (replacements.isEmpty()) emptyMap() else commit(snapshot) { state ->
                if (state.sources.none { it.treeUri == treeUri }) return@commit emptyMap()
                // 歌单换号后可能来不及导入新文件，重启时旧编号加相同修改时间会被当成用户跳过的文件
                val reused = mediaStore.reusedReferences(replacements, scanned.songs, state.knownFiles(treeUri))
                if (reused.isNotEmpty()) snapshot.write(state.withoutFiles(reused))
                mediaStore.apply(replacements)
            }
            if (scanned.failedCount == 0 && replacements.size > repaired.size) {
                val known = recordMutex.withLock { snapshot.read() }.knownFiles(treeUri)
                mediaStore.noteBlockedRows(source, known, replacements, repaired, probe)
            }
            val unread = refreshModifiedSongs(treeUri, observer.files, scanned.songs, probe, snapshot)
            // 未完成换号的地址不能提前写回，否则中断后第一次部分扫描就会把旧编号重新记为已知
            val pending = candidates.mapNotNullTo(HashSet()) { (path, song) -> song.mediaUri.takeUnless { path in repaired } }
            val observed = if (pending.isEmpty()) observer.files else observer.files - pending
            commitChanges(source, observed, scanned, unread, snapshot, repaired, probe)
        } else {
            null
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(TAG, "本地音乐自动刷新失败: ${error.message}")
        null
    }

    /** 重新读取改动过的标签，返回暂时打不开的文件；放在提交之前，取消后下次会重来 */
    private suspend fun refreshModifiedSongs(
        treeUri: String?,
        observed: LocalLibraryFiles,
        scannedSongs: List<SongItem>,
        probe: LocalLibraryFileProbe,
        snapshot: LocalLibraryRefreshSnapshot
    ): Set<String> {
        if (scannedSongs.isEmpty()) return emptySet()
        val known = recordMutex.withLock { snapshot.read() }.knownFiles(treeUri)
        val modified = diffLocalLibrary(known, observed, scannedSongs, libraryEntries()).modified
        val (readable, unreadable) = modified.entries.partition { (_, entry) -> probe.isReadable(entry) }
        if (readable.isNotEmpty()) {
            playlists().refreshScannedLocalSongMetadata(readable.map { it.value }, includeEmbeddedAssets = true)
        }
        return unreadable.mapTo(HashSet()) { it.key }
    }

    /** 扫描期间用户可能导入或移除了歌曲，提交前按最新的歌单和记录重新对照 */
    private suspend fun commitChanges(
        source: LocalLibrarySource,
        observed: LocalLibraryFiles,
        scanned: LocalAudioImportResult,
        unread: Set<String>,
        snapshot: LocalLibraryRefreshSnapshot,
        repaired: Map<String, String>,
        probe: LocalLibraryFileProbe
    ): LocalLibraryRefreshResult = commit(snapshot) { state ->
        val treeUri = source.treeUri
        // 扫描期间这个来源所在的文件夹被移除了，结果作废，写回去会让它继续被扫描
        if (state.sources.none { it.treeUri == treeUri }) return@commit LocalLibraryRefreshResult()
        if (scanned.songs.isEmpty()) {
            val previous = state.filesOf(treeUri)
            if (observed.any { (key, modified) -> previous[key] != modified }) {
                snapshot.write(state.withSource(LocalLibrarySource(treeUri, previous + observed)))
            }
            return@commit LocalLibraryRefreshResult(updated = repaired.size)
        }
        val known = state.knownFiles(treeUri)
        val baseline = if (repaired.isEmpty()) known else known - repaired.values
        val diff = diffLocalLibrary(baseline, observed, scanned.songs, libraryEntries())
            .confirmMoves(source, probe, complete = scanned.failedCount == 0, known = known)
        // 应用自己的下载由下载管理负责，不作为新增文件混进本地歌单
        val incoming = state.withoutRemovedFolders(diff.additions.filterNot(isManagedDownload))
        val added = if (incoming.isEmpty()) 0 else {
            playlists().addScannedSongsToLocalFilesPlaylistWithResult(incoming).addedCount
        }
        // 由歌单在提交时合并用户的最新编辑，这里读到的条目可能已经过时
        playlists().applySongMetadataUpdates(diff.moves.map(::moveUpdate))
        // 没读到标签的文件保留旧的修改时间，下次仍会重试
        val vacated = diff.moves.flatMapTo(HashSet()) { libraryKeysOf(it.entry) } - observed.keys
        val confirmed = observed - (unread + diff.deferred)
        val recorded = state.withoutFiles(vacated)
            .let { it.withSource(LocalLibrarySource(treeUri, it.filesOf(treeUri) + confirmed)) }
        if (recorded != state) snapshot.write(recorded)
        val updated = (diff.modified.keys - unread) + repaired.keys
        LocalLibraryRefreshResult(added = added, updated = updated.size + diff.moves.size)
    }

    private fun moveUpdate(move: LocalLibraryMove): SongMetadataUpdate {
        val scanned = hydrateScannedSongRawIdentity(context, move.scanned)
        return SongMetadataUpdate(originalSong = move.entry, newSongInfo = move.copy(scanned = scanned).scannedWithUserEdits())
    }

    /**
     * 没扫描到的条目确认文件不存在后才移出歌单，拿不准的一律保留。
     *
     * 只忘掉随条目一起移除的文件，它们再次出现时算新增；
     * 不在歌单里的是用户没有勾选或已经移除的，文件离开多久都要记得。
     */
    private suspend fun removeMissingEntries(seen: Set<String>, probe: LocalLibraryFileProbe): Int {
        val candidates = libraryEntries().filter { entry ->
            localLibraryFileKey(entry) !in seen && probe.stateOf(entry) == LocalLibraryFileState.MISSING &&
                !isManagedDownload(entry)
        }.toSet()
        if (candidates.isEmpty()) return 0
        // 标签编辑器常常先删除再写回，稍后复查
        delay(missingRecheckDelay)
        return commit { state ->
            val missing = libraryEntries().filter { entry ->
                entry in candidates && probe.stateOf(entry) == LocalLibraryFileState.MISSING
            }
            if (missing.isNotEmpty()) {
                // 先忘掉再移除：中途退出时条目还在，下次会继续移除
                store.write(state.withoutFiles(missing.flatMapTo(HashSet(), ::libraryKeysOf)))
                playlists().removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, missing)
            }
            missing.size
        }
    }

    private suspend fun containsLibrarySong(songs: List<SongItem>): Boolean {
        if (!playlists().awaitInitialized()) return false
        val scanned = songs.mapNotNullTo(HashSet(), ::localLibraryFileKey)
        return libraryEntries().any { localLibraryFileKey(it) in scanned }
    }

    private fun libraryEntries(): List<SongItem> =
        LocalFilesPlaylist.firstOrNull(playlists().playlists.value, context)
            ?.songs
            .orEmpty()
            .filter { LocalSongSupport.isLocalSong(it, context) && localLibraryFileKey(it) != null }

    private companion object {
        const val TAG = "LocalLibraryRefresh"
        const val STORE_FILE_NAME = "local_library_refresh_v1.json"
        val MISSING_RECHECK_DELAY = 2.seconds
        val scanIds = LocalAudioImportScanIds()
    }
}
