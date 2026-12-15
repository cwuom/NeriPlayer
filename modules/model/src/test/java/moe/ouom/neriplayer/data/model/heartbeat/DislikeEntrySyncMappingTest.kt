package moe.ouom.neriplayer.data.model.heartbeat

import moe.ouom.neriplayer.data.model.sync.DISLIKE_KIND_ARTIST
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 本地条目与同步条目互转的测试。
 *
 * 重点覆盖类型容错、显式策略保留、本地专有字段与修改时间回退
 */
class DislikeEntrySyncMappingTest {

    @Test
    fun `toSyncDislikeEntry keeps policy fields`() {
        val local = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            suppressCount = 3,
            suppressUsed = 1,
            blockUntilMs = 5_000L,
            createdAtMs = 100L,
            updatedAtMs = 200L,
            exhaustedAtMs = 150L,
            title = "song",
            subtitle = "artist",
            coverUrl = "cover",
        )

        val sync = local.toSyncDislikeEntry()

        assertEquals("netease:1", sync.key)
        assertEquals("SONG", sync.kind)
        assertEquals(3, sync.suppressCount)
        assertEquals(1, sync.suppressUsed)
        assertEquals(5_000L, sync.blockUntilMs)
        assertEquals(200L, sync.updatedAtMs)
        assertEquals("song", sync.title)
        assertEquals("artist", sync.subtitle)
        assertEquals(local.copy(exhaustedAtMs = null, coverUrl = null), sync.toDislikeEntry())
    }

    @Test
    fun `toSyncDislikeEntry falls back to createdAt when updatedAt missing`() {
        val local = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            createdAtMs = 100L,
        )

        assertEquals(100L, local.toSyncDislikeEntry().updatedAtMs)
    }

    @Test
    fun `toSyncDislikeEntry maps artist kind`() {
        val local = DislikeEntry("artist:xxx", DislikeKind.ARTIST, createdAtMs = 1L)

        assertEquals(DISLIKE_KIND_ARTIST, local.toSyncDislikeEntry().kind)
    }

    @Test
    fun `toDislikeEntry preserves explicit exhausted limits outside the template range`() {
        val sync = SyncDislikeEntry(
            key = "netease:1",
            kind = "SONG",
            suppressCount = 0,
            suppressUsed = -1,
            blockUntilMs = -5L,
            createdAtMs = 100L,
            updatedAtMs = 200L,
        )

        val local = sync.toDislikeEntry()

        assertEquals(0, local.suppressCount)
        assertEquals(0, local.suppressUsed)
        assertEquals(-5L, local.blockUntilMs)
        assertEquals(100L, local.createdAtMs)
        assertFalse(local.isBlockingAt(0L))
        assertFalse(sync.copy(blockUntilMs = null).toDislikeEntry().isBlockingAt(0L))
        assertFalse(sync.copy(suppressCount = null).toDislikeEntry().isBlockingAt(0L))
    }

    @Test
    fun `toDislikeEntry maps unknown kind to song`() {
        val sync = SyncDislikeEntry(key = "x", kind = "WHATEVER", createdAtMs = 1L)

        assertEquals(DislikeKind.SONG, sync.toDislikeEntry().kind)
    }

    @Test
    fun `toDislikeEntry never restores exhaustedAtMs`() {
        val sync = SyncDislikeEntry(key = "x", kind = "SONG", createdAtMs = 1L)

        assertEquals(null, sync.toDislikeEntry().exhaustedAtMs)
    }
}
