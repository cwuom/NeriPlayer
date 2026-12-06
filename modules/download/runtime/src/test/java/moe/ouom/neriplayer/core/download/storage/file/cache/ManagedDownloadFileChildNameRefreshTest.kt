package moe.ouom.neriplayer.core.download.storage.file.cache

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ManagedDownloadFileChildNameRefreshTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `a fresh complete listing is reused instead of rereading the directory`() {
        val directory = temporaryFolder.newFolder("music")
        File(directory, "Song.flac").createNewFile()
        val cache = ManagedDownloadFileChildNameCache(writeCacheValidateIntervalMs = Long.MAX_VALUE)

        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, "Song.flac"))
        File(directory, "Other.flac").createNewFile()

        assertEquals("Other.flac", cache.reserveUniqueName(directory, "Other.flac"))
        assertEquals("Song (2).flac", cache.reserveUniqueName(directory, "Song.flac"))
    }

    @Test
    fun `a stale listing is reread from the directory`() {
        val directory = temporaryFolder.newFolder("music")
        File(directory, "Song.flac").createNewFile()
        val cache = ManagedDownloadFileChildNameCache(writeCacheValidateIntervalMs = Long.MIN_VALUE)

        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, "Song.flac"))
        File(directory, "Other.flac").createNewFile()

        assertEquals("Other (1).flac", cache.reserveUniqueName(directory, "Other.flac"))
    }

    @Test
    fun `remembered names alone do not count as a complete listing`() {
        val directory = temporaryFolder.newFolder("music")
        File(directory, "Song.flac").createNewFile()
        val cache = ManagedDownloadFileChildNameCache(writeCacheValidateIntervalMs = Long.MAX_VALUE)
        cache.rememberName(directory, "Remembered.flac")

        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, "Song.flac"))
        assertEquals("Remembered.flac", cache.reserveUniqueName(directory, "Remembered.flac"))
    }

    @Test
    fun `a forgotten name does not extend the listing trust window`() {
        val directory = temporaryFolder.newFolder("music")
        File(directory, "Song.flac").createNewFile()
        var now = 0L
        val cache = ManagedDownloadFileChildNameCache(
            writeCacheValidateIntervalMs = 60_000L,
            nowMs = { now }
        )

        // 触发一次完整列举，快照时间戳记为 0
        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, "Song.flac"))

        now = 50_000L
        // 进程外新增文件：只有重新列举才看得到
        File(directory, "External.flac").createNewFile()
        cache.forgetName(directory, "Song.flac")

        // 距最初列举已 70s，超过 60s 的有效期，必须重新列举才能拿到正确的续名
        now = 70_000L
        assertEquals("External (1).flac", cache.reserveUniqueName(directory, "External.flac"))
    }

    @Test
    fun `a failed listing is not cached as an empty directory`() {
        val directory = temporaryFolder.newFolder("music")
        File(directory, "Existing.flac").createNewFile()
        val flakyDirectory = object : File(directory.absolutePath) {
            var failListing = true

            override fun listFiles(): Array<File>? {
                return if (failListing) null else super.listFiles()
            }
        }
        val cache = ManagedDownloadFileChildNameCache(writeCacheValidateIntervalMs = 60_000L)

        assertEquals("New.flac", cache.reserveUniqueName(flakyDirectory, "New.flac"))

        // 列举恢复后必须重新读取目录，不能沿用"列举失败"时缓存的空快照
        flakyDirectory.failListing = false
        assertEquals(
            "Existing (1).flac",
            cache.reserveUniqueName(flakyDirectory, "Existing.flac")
        )
    }

    @Test
    fun `a missing directory starts from an empty listing`() {
        val directory = File(temporaryFolder.root, "missing")
        val cache = ManagedDownloadFileChildNameCache(writeCacheValidateIntervalMs = Long.MAX_VALUE)

        assertEquals("Song.flac", cache.reserveUniqueName(directory, "Song.flac"))
        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, "Song.flac"))
    }
}
