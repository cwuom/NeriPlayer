package moe.ouom.neriplayer.data.local.refresh

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.audioimport.LocalAudioImportManager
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
            LocalAudioImportManager.scanner.scanSelectedSongs(context.applicationContext, treeUri?.toUri(), selection)
        },
        isManagedDownload = { song ->
            LocalMediaHostAccess.downloads.isLikelyManagedDownloadSong(context.applicationContext, song)
        }
    )

    private val mutex = Mutex()

    /**
     * 记下一次手动扫描的来源和它列出的全部文件，之后的自动刷新只补充新出现的文件。
     *
     * [imported] 为假表示用户还没有导入：已有本地歌曲、但还没有扫描记录的旧版本用户借此补上记录。
     */
    suspend fun recordScan(folderUri: Uri?, songs: List<SongItem>, imported: Boolean) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val state = store.read()
                if (!imported && (state.sources.isNotEmpty() || !containsLibrarySong(songs))) return@withLock
                val treeUri = folderUri?.toString()
                val known = state.sources.firstOrNull { it.treeUri == treeUri }?.files.orEmpty()
                store.write(
                    state.withSource(LocalLibrarySource(treeUri, known + libraryFilesOf(songs)))
                        .copy(volumes = state.volumes + storage.mountedVolumes())
                )
            }
        }
    }

    suspend fun refresh(): LocalLibraryRefreshResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val before = store.read()
            if (before.sources.none(::isReadable) || !playlists().awaitInitialized()) {
                return@withLock LocalLibraryRefreshResult()
            }
            var state = before.copy(volumes = before.volumes + storage.mountedVolumes())
            val probe = LocalLibraryFileProbe(storage, knownVolumes = state.volumes)
            val seen = HashSet<String>()
            var result = LocalLibraryRefreshResult()
            before.sources.filter(::isReadable).forEach { source ->
                val observer = LocalLibraryScanObserver(source.files)
                val changes = refreshSource(source, observer) ?: return@forEach
                seen += observer.files.keys
                result = result.copy(added = result.added + changes.added, updated = result.updated + changes.updated)
                state = state.withSource(
                    source.copy(files = nextLibraryFiles(source.files, observer.files, probe::isMissing))
                )
            }
            val removed = removeMissingEntries(seen, probe)
            if (state != before) store.write(state)
            result.copy(removed = removed).also { refreshed ->
                if (refreshed != LocalLibraryRefreshResult()) NPLogger.i(TAG, "本地音乐自动刷新: $refreshed")
            }
        }
    }

    private fun isReadable(source: LocalLibrarySource): Boolean =
        source.treeUri?.let(storage::canReadTree) ?: storage.canReadAudio()

    /** 扫描或写入失败时返回空，这个来源保留原来的记录，下次再试 */
    private suspend fun refreshSource(
        source: LocalLibrarySource,
        observer: LocalLibraryScanObserver
    ): LocalLibraryRefreshResult? = try {
        val scanned = sourceScan.scan(source.treeUri, observer)
        if (scanned.completed) applyChanges(source, observer, scanned.songs) else null
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(TAG, "本地音乐自动刷新失败: ${error.message}")
        null
    }

    private suspend fun applyChanges(
        source: LocalLibrarySource,
        observer: LocalLibraryScanObserver,
        scannedSongs: List<SongItem>
    ): LocalLibraryRefreshResult {
        val diff = diffLocalLibrary(source.files, observer.files, scannedSongs, libraryEntries())
        // 应用自己的下载由下载管理负责，不作为新增文件混进本地歌单
        val incoming = diff.additions.filterNot(isManagedDownload) + diff.moves.map { it.scannedWithUserEdits() }
        val added = if (incoming.isEmpty()) 0 else {
            playlists().addScannedSongsToLocalFilesPlaylistWithResult(incoming).addedCount
        }
        if (diff.modified.isNotEmpty()) {
            playlists().refreshScannedLocalSongMetadata(diff.modified, includeEmbeddedAssets = true)
        }
        return LocalLibraryRefreshResult(added = added, updated = diff.modified.size + diff.moves.size)
    }

    private suspend fun removeMissingEntries(seen: Set<String>, probe: LocalLibraryFileProbe): Int {
        val candidates = libraryEntries().filter { entry ->
            localLibraryFileKey(entry) !in seen && probe.stateOf(entry) == LocalLibraryFileState.MISSING
        }
        if (candidates.isEmpty()) return 0
        // 标签编辑器常常先删除再写回，稍等后仍不存在才移除
        delay(missingRecheckDelay)
        val missing = candidates.filter { entry ->
            probe.stateOf(entry) == LocalLibraryFileState.MISSING && !isManagedDownload(entry)
        }
        if (missing.isEmpty()) return 0
        playlists().removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, missing)
        return missing.size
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
    }
}
