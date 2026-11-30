package moe.ouom.neriplayer.data.local.storage.scan

import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.storage.source.StorageLocations
import moe.ouom.neriplayer.data.local.storage.source.StorageUsageSource
import moe.ouom.neriplayer.data.model.storage.FileStats
import moe.ouom.neriplayer.data.model.storage.ManagedDownloadLibraryUsage
import moe.ouom.neriplayer.data.model.storage.StorageDownloadIndexStats
import moe.ouom.neriplayer.data.model.storage.StoragePlatformCacheStats
import moe.ouom.neriplayer.data.model.storage.StorageUsageItemKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackMediaCacheStorageUsageTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun playbackStorageUsesTheSamePersistentRootAsUserData() {
        val locations = locations()

        assertEquals(File(locations.filesDir, "media_cache"), locations.mediaCacheDir)
    }

    @Test
    fun persistentAndLegacyAudioAreCountedOnceOutsideUserData() = runBlocking {
        val locations = locations()
        write(File(locations.filesDir, "media_cache"), "audio.exo", 11)
        write(File(locations.filesDir, "media_cache"), "1.uid", 3)
        write(File(locations.cacheDir, "media_cache"), "audio.exo", 17)
        write(File(locations.cacheDir, "media_cache"), "2.uid", 5)
        write(locations.filesDir, "settings", 7)
        write(locations.cacheDir, "unmanaged", 2)

        val snapshot = StorageUsageScanner(locations, EmptySource).scan()

        assertEquals(FileStats(36, 4), snapshot.items.getValue(StorageUsageItemKind.AudioCache).stats)
        assertEquals(FileStats(7, 1), snapshot.items.getValue(StorageUsageItemKind.AppData).stats)
        assertEquals(FileStats(2, 1), snapshot.items.getValue(StorageUsageItemKind.ProtectedCache).stats)
        assertEquals(45L, snapshot.items.values.sumOf { it.stats.sizeBytes })
    }

    @Test
    fun parkedLegacyCacheRemainsVisibleAfterAnInterruptedMigration() = runBlocking {
        val locations = locations()
        write(File(locations.filesDir, "media_cache"), "current.exo", 11)
        write(File(locations.filesDir, "media_cache_legacy"), "old.exo", 17)

        val snapshot = StorageUsageScanner(locations, EmptySource).scan()

        assertEquals(FileStats(28, 2), snapshot.items.getValue(StorageUsageItemKind.AudioCache).stats)
        assertEquals(FileStats.Empty, snapshot.items.getValue(StorageUsageItemKind.AppData).stats)
        assertEquals(28L, snapshot.items.values.sumOf { it.stats.sizeBytes })
    }

    @Test
    fun recoveryStoreRemainsAudioStorageRatherThanDuplicatedUserData() = runBlocking {
        val locations = locations()
        write(File(locations.filesDir, "media_cache"), "current.exo", 11)
        write(File(locations.filesDir, "media_cache_recovery"), "recovered.exo", 17)

        val snapshot = StorageUsageScanner(locations, EmptySource).scan()

        assertEquals(FileStats(28, 2), snapshot.items.getValue(StorageUsageItemKind.AudioCache).stats)
        assertEquals(FileStats.Empty, snapshot.items.getValue(StorageUsageItemKind.AppData).stats)
        assertEquals(28L, snapshot.items.values.sumOf { it.stats.sizeBytes })
    }

    private fun locations(): StorageLocations {
        val root = temporary.newFolder()
        return StorageLocations(
            filesDir = File(root, "files").apply { mkdirs() },
            cacheDir = File(root, "cache").apply { mkdirs() },
            diagnosticsDir = File(root, "external").apply { mkdirs() },
            databaseFiles = emptyList(),
            downloadMetadataFiles = emptyList()
        )
    }

    private fun write(directory: File, name: String, bytes: Int) {
        check(directory.isDirectory || directory.mkdirs())
        File(directory, name).writeBytes(ByteArray(bytes))
    }

    private object EmptySource : StorageUsageSource {
        override suspend fun downloadLibraryUsage() = ManagedDownloadLibraryUsage.Empty
        override suspend fun platformCacheStats() = emptyMap<String, StoragePlatformCacheStats>()
        override suspend fun downloadIndexStats() = StorageDownloadIndexStats.Empty
    }
}
