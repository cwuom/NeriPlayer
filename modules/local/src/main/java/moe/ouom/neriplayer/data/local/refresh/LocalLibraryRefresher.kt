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
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult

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

    /**
     * 记下一次手动扫描的来源和它列出的全部文件，之后的自动刷新只补充新出现的文件。
     *
     * [imported] 为假表示用户还没有导入：已有本地歌曲、但还没有扫描记录的旧版本用户借此补上记录。
     */
    suspend fun recordScan(folderUri: Uri?, songs: List<SongItem>, imported: Boolean) {
        withContext(Dispatchers.IO) {
            recordMutex.withLock {
                val state = store.read()
                if (!imported && (state.sources.isNotEmpty() || !containsLibrarySong(songs))) return@withLock
                val treeUri = folderUri?.toString()
                // 见过的文件沿用原来的修改时间，改动过的标签由下一次刷新重新读取
                val files = libraryFilesOf(songs) + state.filesOf(treeUri)
                store.write(
                    state.withSource(LocalLibrarySource(treeUri, files))
                        .copy(volumes = state.volumes + storage.mountedVolumes())
                )
            }
        }
    }

    suspend fun refresh(): LocalLibraryRefreshResult = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            val sources = store.read().sources.filter(::isReadable)
            if (sources.isEmpty() || !playlists().awaitInitialized()) return@withLock LocalLibraryRefreshResult()
            val probe = LocalLibraryFileProbe(storage, knownVolumes = rememberMountedVolumes())
            val seen = HashSet<String>()
            var result = LocalLibraryRefreshResult()
            sources.forEach { source ->
                val changes = refreshSource(source.treeUri, probe, seen) ?: return@forEach
                result = result.copy(added = result.added + changes.added, updated = result.updated + changes.updated)
            }
            result.copy(removed = forgetMissingFiles(seen, probe)).also { refreshed ->
                if (refreshed != LocalLibraryRefreshResult()) NPLogger.i(TAG, "本地音乐自动刷新: $refreshed")
            }
        }
    }

    private fun isReadable(source: LocalLibrarySource): Boolean =
        source.treeUri?.let(storage::canReadTree) ?: storage.canReadAudio()

    private suspend fun rememberMountedVolumes(): Set<String> = commit { state ->
        val volumes = state.volumes + storage.mountedVolumes()
        if (volumes != state.volumes) store.write(state.copy(volumes = volumes))
        volumes
    }

    /**
     * 歌单和扫描记录必须一起落盘：中途取消会留下「已加入歌单但没有记录」的歌曲，
     * 用户移除后又会被当成新增。
     */
    private suspend fun <T> commit(block: suspend (LocalLibraryRefreshState) -> T): T = recordMutex.withLock {
        withContext(NonCancellable) { block(store.read()) }
    }

    /** 扫描或写入失败时返回空，这个来源保留原来的记录，下次再试 */
    private suspend fun refreshSource(
        treeUri: String?,
        probe: LocalLibraryFileProbe,
        seen: MutableSet<String>
    ): LocalLibraryRefreshResult? = try {
        val observer = LocalLibraryScanObserver(store.read().knownFiles(treeUri))
        val scanned = sourceScan.scan(treeUri, observer)
        if (scanned.completed) {
            seen += observer.files.keys
            val unread = refreshModifiedSongs(treeUri, observer.files, scanned.songs, probe)
            commitChanges(treeUri, observer.files, scanned.songs, unread)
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
        probe: LocalLibraryFileProbe
    ): Set<String> {
        val known = store.read().knownFiles(treeUri)
        val modified = diffLocalLibrary(known, observed, scannedSongs, libraryEntries()).modified
        val (readable, unreadable) = modified.entries.partition { (_, entry) -> probe.isReadable(entry) }
        if (readable.isNotEmpty()) {
            playlists().refreshScannedLocalSongMetadata(readable.map { it.value }, includeEmbeddedAssets = true)
        }
        return unreadable.mapTo(HashSet()) { it.key }
    }

    /** 扫描期间用户可能导入或移除了歌曲，提交前按最新的歌单和记录重新对照 */
    private suspend fun commitChanges(
        treeUri: String?,
        observed: LocalLibraryFiles,
        scannedSongs: List<SongItem>,
        unread: Set<String>
    ): LocalLibraryRefreshResult = commit { state ->
        val diff = diffLocalLibrary(state.knownFiles(treeUri), observed, scannedSongs, libraryEntries())
        // 应用自己的下载由下载管理负责，不作为新增文件混进本地歌单
        val incoming = diff.additions.filterNot(isManagedDownload) + diff.moves.map { it.scannedWithUserEdits() }
        val added = if (incoming.isEmpty()) 0 else {
            playlists().addScannedSongsToLocalFilesPlaylistWithResult(incoming).addedCount
        }
        // 没读到标签的文件保留旧的修改时间，下次仍会重试
        val recorded = state.withSource(LocalLibrarySource(treeUri, state.filesOf(treeUri) + (observed - unread)))
        if (recorded != state) store.write(recorded)
        LocalLibraryRefreshResult(added = added, updated = (diff.modified.keys - unread).size + diff.moves.size)
    }

    /** 没扫描到的文件确认不存在后才移出歌单并忘掉，拿不准的一律保留 */
    private suspend fun forgetMissingFiles(seen: Set<String>, probe: LocalLibraryFileProbe): Int {
        val entries = libraryEntries().filter { entry ->
            localLibraryFileKey(entry) !in seen && probe.stateOf(entry) == LocalLibraryFileState.MISSING
        }
        val files = store.read().sources.flatMapTo(HashSet()) { it.files.keys }
            .filter { it !in seen && isLibraryPathKey(it) && probe.isMissing(it) }
        if (entries.isEmpty() && files.isEmpty()) return 0
        // 标签编辑器常常先删除再写回；用户移除过的歌曲也要复查，忘得太早会在写回后被当成新增
        delay(missingRecheckDelay)
        return commit { state ->
            val missing = entries.filter { entry ->
                probe.stateOf(entry) == LocalLibraryFileState.MISSING && !isManagedDownload(entry)
            }
            if (missing.isNotEmpty()) {
                playlists().removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, missing)
            }
            val forgotten = files.filterTo(HashSet(), probe::isMissing)
            if (forgotten.isNotEmpty()) store.write(state.withoutFiles(forgotten))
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
