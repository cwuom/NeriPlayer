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
    fun `reserving and remembering names do not renew an old listing`() {
        val directory = temporaryFolder.newFolder("music")
        var now = 0L
        val cache = ManagedDownloadFileChildNameCache(60_000L) { now }
        cache.reserveUniqueName(directory, "A.flac")
        File(directory, "External.flac").createNewFile()

        now = 50_000L
        cache.reserveUniqueName(directory, "B.flac")
        cache.rememberName(directory, "A.flac")

        now = 70_000L
        assertEquals("External (1).flac", cache.reserveUniqueName(directory, "External.flac"))
        assertEquals("B (1).flac", cache.reserveUniqueName(directory, "B.flac"))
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
        assertEquals("New (1).flac", cache.reserveUniqueName(flakyDirectory, "New.flac"))
        assertEquals(
            "Existing (1).flac",
            cache.reserveUniqueName(flakyDirectory, "Existing.flac")
        )
    }

    @Test
    fun `a failed listing still avoids occupied file names on that attempt`() {
        val directory = object : File(temporaryFolder.newFolder("music").absolutePath) {
            override fun listFiles(): Array<File>? = null
        }
        File(directory, "Song.flac").writeText("existing")
        File(directory, "Song (1).flac").writeText("another")
        val cache = ManagedDownloadFileChildNameCache(60_000L)

        assertEquals("Song (2).flac", cache.reserveUniqueName(directory, "Song.flac"))
        assertEquals("Song (3).flac", cache.reserveUniqueName(directory, "Song.flac"))
    }

    @Test
    fun `refresh retains live pending files and retires missing ones`() {
        val directory = temporaryFolder.newFolder("music")
        val pending = File(temporaryFolder.newFolder("pending"), "audio").apply { writeText("audio") }
        val cache = ManagedDownloadFileChildNameCache(Long.MIN_VALUE)

        cache.rememberName(directory, "Song.flac", pending)
        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, "Song.flac"))
        check(pending.delete())
        assertEquals("Song.flac", cache.reserveUniqueName(directory, "Song.flac"))
    }

    @Test
    fun `deleting pending audio keeps a published file occupied`() {
        val directory = temporaryFolder.newFolder("music")
        val pending = File(temporaryFolder.root, "audio.pending")
        val cache = ManagedDownloadFileChildNameCache(60_000L)
        val name = cache.reserveUniqueName(directory, "Song.flac")
        cache.rememberName(directory, name, pending)
        File(directory, name).writeText("published")
        cache.forgetName(directory, name, pending)

        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, name))
    }

    @Test
    fun `a missing directory starts from an empty listing`() {
        val directory = File(temporaryFolder.root, "missing")
        val cache = ManagedDownloadFileChildNameCache(writeCacheValidateIntervalMs = Long.MAX_VALUE)

        assertEquals("Song.flac", cache.reserveUniqueName(directory, "Song.flac"))
        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, "Song.flac"))
    }

    @Test
    fun `reserved names survive a listing refresh`() {
        val directory = temporaryFolder.newFolder("music")
        // 每次都过期，保证两次续名之间真的重新列举了目录
        val cache = ManagedDownloadFileChildNameCache(writeCacheValidateIntervalMs = Long.MIN_VALUE)

        // 名字还没落盘，磁盘列举看不到它；刷新快照时不能把它丢掉，
        // 否则两个并发写者会同时拿到 Song.flac
        assertEquals("Song.flac", cache.reserveUniqueName(directory, "Song.flac"))
        assertEquals("Song (1).flac", cache.reserveUniqueName(directory, "Song.flac"))
    }

    @Test
    fun `a released reservation is not carried across refreshes`() {
        val directory = temporaryFolder.newFolder("music")
        val cache = ManagedDownloadFileChildNameCache(writeCacheValidateIntervalMs = Long.MIN_VALUE)

        // 预留后写元数据失败时提交层会 forgetName 释放；释放过的名字不能被带进后续快照，
        // 否则每次重试都会白白跳过一个后续名
        assertEquals("Song.flac", cache.reserveUniqueName(directory, "Song.flac"))
        cache.forgetName(directory, "Song.flac")

        assertEquals("Song.flac", cache.reserveUniqueName(directory, "Song.flac"))
    }
}
