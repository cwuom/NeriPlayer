package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStartupRecovery
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.TemporaryDirectoryEntries
import moe.ouom.neriplayer.core.download.catalog.readDownloadedSongsCatalog
import moe.ouom.neriplayer.core.download.catalog.writeDownloadedSongsCatalog
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.operation.rootKeyForResolvedRoot
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotDiskCache
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotIndex
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotJsonCodec
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotRoomStore
import moe.ouom.neriplayer.core.download.storage.snapshot.runInChildJvm
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.SyncMetadataDao
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * 冷启动会同时读曲库目录、下载索引和每首歌的元数据，三处都带着同一份歌词。
 * 整个应用通常只有 256 MB 堆，下载这一侧要在远小于它的上限里跑完
 */
class ManagedDownloadColdStartMemoryTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `a cold start with 1748 downloads does not hold several copies of every lyric`() {
        val library = temporaryFolder.newFolder()
        writeLibrary(library)

        runInChildJvm(
            // 并行回收器在内存几乎耗尽时直接报 OOM，不会拖到超时
            vmOptions = listOf("-Xmx96m", "-XX:+UseParallelGC", "-XX:+ExitOnOutOfMemoryError"),
            log = temporaryFolder.newFile(),
            mainClass = ManagedDownloadColdStartProcess::class.java,
            library.absolutePath
        )
    }

    private fun writeLibrary(root: File) {
        val context = mock(Context::class.java)
        `when`(context.filesDir).thenReturn(root)
        val metadata = (0 until DOWNLOAD_COUNT).associate { index -> "song-$index.mp3" to metadata(index) }
        val audio = metadata.keys.map { name -> storedEntry(root, name) }
        metadata.forEach { (name, song) ->
            File(root, "$name.npmeta.json")
                .writeText(ManagedDownloadStorageJsonCodec.downloadedAudioMetadataToJson(song).toString())
        }
        ManagedDownloadSnapshotDiskCache.cacheFile(context).bufferedWriter().use { writer ->
            val snapshot = ManagedDownloadSnapshotIndex.compose(
                audioEntries = audio,
                metadataEntries = emptyList(),
                metadataByAudioName = metadata,
                coverEntries = emptyList(),
                lyricEntries = emptyList()
            )
            ManagedDownloadSnapshotJsonCodec.write(writer, libraryKey(root), snapshot)
        }
        File(root, CATALOG_FILE).bufferedWriter().use { writer ->
            val songs = metadata.entries.mapIndexed { index, (name, song) ->
                DownloadedSong(
                    id = index.toLong(), name = name, artist = "Artist", album = "Album",
                    filePath = File(root, name).path, fileSize = 42L, downloadTime = 1L,
                    matchedLyric = song.matchedLyric,
                    matchedTranslatedLyric = song.matchedTranslatedLyric
                )
            }
            writeDownloadedSongsCatalog(writer, libraryKey(root), songs)
        }
    }

    private fun metadata(index: Int): DownloadedAudioMetadata {
        val lyric = lyric(index, "原文", LYRIC_LENGTH)
        val translation = lyric(index, "翻译", TRANSLATION_LENGTH)
        return DownloadedAudioMetadata(
            stableKey = "song-$index", audioFileName = "song-$index.mp3",
            matchedLyric = lyric, originalLyric = lyric,
            matchedTranslatedLyric = translation, originalTranslatedLyric = translation,
            downloadFinalized = true,
            metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED
        )
    }

    private fun lyric(index: Int, kind: String, length: Int): String = buildString {
        while (this.length < length) append("[00:01.00]第").append(index).append("首歌的").append(kind).append('\n')
    }.take(length)
}

private const val DOWNLOAD_COUNT = 1_748
private const val LYRIC_LENGTH = 4_200
private const val TRANSLATION_LENGTH = 590
private const val CATALOG_FILE = "catalog.json"

/** 要和清理流程自己算出的一致，不然它读不到存下的索引，也就测不到那份内存 */
private fun libraryKey(root: File): String = rootKeyForResolvedRoot(ManagedDownloadRootHandle.FileRoot(root))

private fun storedEntry(root: File, name: String): StoredEntry {
    val path = File(root, name).path
    return StoredEntry(name, path, "file://$path", path, 42L, 1L)
}

internal object ManagedDownloadColdStartProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val root = File(args.single())
        val catalog = File(root, CATALOG_FILE).bufferedReader().use { reader ->
            readDownloadedSongsCatalog(reader, libraryKey(root))
        }
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.filesDir).thenReturn(root)

        val cacheStore = snapshotCacheStore(context, root)
        val recovery = artifactRecovery(context, root, cacheStore)
        val start = CountDownLatch(1)
        val executor = Executors.newCachedThreadPool()
        val cleanup = executor.submit(Callable {
            start.await()
            recovery.cleanupUnfinalizedDownloadArtifacts(context)
        })
        val restores = List(3) {
            executor.submit(Callable<DownloadLibrarySnapshot?> {
                start.await()
                cacheStore.cachedSnapshot(context)
            })
        }
        start.countDown()

        assertEquals(StartupRecoveryResult(), cleanup.get(50, TimeUnit.SECONDS))
        restores.forEach { restore ->
            assertEquals(DOWNLOAD_COUNT, restore.get(50, TimeUnit.SECONDS)?.metadataByAudioName?.size)
        }
        assertEquals(DOWNLOAD_COUNT, catalog?.size)
        exitProcess(0)
    }

    private fun snapshotCacheStore(context: Context, root: File): ManagedDownloadSnapshotCacheStore {
        val database = mock(NeriUserDataDatabase::class.java)
        `when`(database.syncMetadataDao()).thenReturn(mock(SyncMetadataDao::class.java))
        return ManagedDownloadSnapshotCacheStore(
            scope = CoroutineScope(Dispatchers.IO),
            cacheKeyProvider = { libraryKey(root) },
            persistenceStoreProvider = { ManagedDownloadSnapshotRoomStore(context, database) }
        )
    }

    private fun artifactRecovery(
        context: Context,
        root: File,
        cacheStore: ManagedDownloadSnapshotCacheStore
    ): ManagedDownloadStorageArtifactRecovery {
        val handle = ManagedDownloadRootHandle.FileRoot(root)
        val access = mock(ManagedDownloadStorageDirectoryAccess::class.java)
        `when`(access.resolveRootBlocking(context)).thenReturn(handle)
        val entries = (0 until DOWNLOAD_COUNT).flatMap { index ->
            listOf(storedEntry(root, "song-$index.mp3"), storedEntry(root, "song-$index.mp3.npmeta.json"))
        }
        val directories = mock(ManagedDownloadTreeDirectories::class.java)
        `when`(directories.refreshManagedMigrationEntries(context, handle)).thenReturn(
            ManagedDownloadTreeDirectories.ManagedMigrationEntriesRefresh(
                rootEntries = entries, coverEntries = emptyList(), lyricEntries = emptyList(), isComplete = true
            )
        )
        val temporaryRoot = mock(ManagedDownloadStorageTemporaryRoot::class.java)
        `when`(temporaryRoot.readTemporaryDirectoryEntries(context, handle, true, true))
            .thenReturn(TemporaryDirectoryEntries(emptyList(), isComplete = true, exists = false))
        return ManagedDownloadStorageArtifactRecovery(
            ManagedDownloadStartupRecovery(),
            directories,
            mock(ManagedDownloadStorageDeletion::class.java),
            access,
            temporaryRoot,
            mock(ManagedDownloadStorageTerminalCleanup::class.java),
            cacheStore
        )
    }
}
