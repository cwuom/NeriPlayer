package moe.ouom.neriplayer.data.model.heartbeat

import moe.ouom.neriplayer.data.model.sync.DISLIKE_KIND_ARTIST
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 本地条目与同步条目互转的测试。
 *
 * 重点覆盖：kind 字符串容错（未知值按歌曲处理）、非法数值清洗、
 * exhaustedAtMs 不外传不落地、updatedAtMs 缺省回退。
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
        )

        val sync = local.toSyncDislikeEntry()

        assertEquals("netease:1", sync.key)
        assertEquals("SONG", sync.kind)
        assertEquals(3, sync.suppressCount)
        assertEquals(1, sync.suppressUsed)
        assertEquals(5_000L, sync.blockUntilMs)
        assertEquals(200L, sync.updatedAtMs)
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
    fun `toDislikeEntry sanitizes invalid values`() {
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

        assertEquals(null, local.suppressCount)
        assertEquals(0, local.suppressUsed)
        assertEquals(null, local.blockUntilMs)
        assertEquals(100L, local.createdAtMs)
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