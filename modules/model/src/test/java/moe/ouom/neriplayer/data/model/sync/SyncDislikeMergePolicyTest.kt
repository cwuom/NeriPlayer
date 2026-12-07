package moe.ouom.neriplayer.data.model.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「不喜欢」名单的合并规则。
 *
 * 两台设备各自增删同一份名单，合并必须同时满足三件事：
 * 1. 只在一侧存在的条目要并入，不能丢
 * 2. 同一 key 两侧都改过，取修改时间较新的一方，避免旧策略覆盖新策略
 * 3. 一侧删过且删除时刻晚于对方最后修改，就不能复活
 *
 * 这些规则都做成纯函数，不碰存储与网络，测试直接跑。
 */
class SyncDislikeMergePolicyTest {

    @Test
    fun `entry only on one side is kept`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", updatedAt = 100L)),
            remote = listOf(entry(key = "netease:2", updatedAt = 200L)),
            deletions = emptyList(),
        )

        assertEquals(setOf("netease:1", "netease:2"), merged.map { it.key }.toSet())
    }

    @Test
    fun `newer update wins for same key`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", suppressCount = 3, updatedAt = 100L)),
            remote = listOf(entry(key = "netease:1", suppressCount = 7, updatedAt = 200L)),
            deletions = emptyList(),
        )

        assertEquals(7, merged.single().suppressCount)
    }

    @Test
    fun `older update loses even when it carries more policies`() {
        val merged = mergeDislikeEntries(
            local = listOf(
                entry(key = "netease:1", suppressCount = 3, blockUntilMs = 9_000L, updatedAt = 400L)
            ),
            remote = listOf(entry(key = "netease:1", permanent = true, updatedAt = 100L)),
            deletions = emptyList(),
        )

        assertEquals(3, merged.single().suppressCount)
        assertFalse(merged.single().permanent)
    }

    @Test
    fun `deletion newer than update removes the entry`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", updatedAt = 100L)),
            remote = emptyList(),
            deletions = listOf(SyncDislikeDeletion(key = "netease:1", deletedAt = 300L)),
        )

        assertTrue(merged.isEmpty())
    }

    @Test
    fun `update newer than deletion revives the entry`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", updatedAt = 500L)),
            remote = emptyList(),
            deletions = listOf(SyncDislikeDeletion(key = "netease:1", deletedAt = 300L)),
        )

        assertEquals("netease:1", merged.single().key)
    }

    @Test
    fun `deletion with later timestamp survives and prunes matching entries`() {
        val kept = mergeDislikeDeletions(
            local = listOf(SyncDislikeDeletion(key = "netease:1", deletedAt = 100L)),
            remote = listOf(SyncDislikeDeletion(key = "netease:1", deletedAt = 300L)),
        )

        assertEquals(300L, kept.single().deletedAt)
    }

    @Test
    fun `deletion pruned when matching entry is newer without losing other tombstones`() {
        val pruned = pruneResolvedDislikeDeletions(
            deletions = listOf(
                SyncDislikeDeletion(key = "netease:1", deletedAt = 100L),
                SyncDislikeDeletion(key = "netease:2", deletedAt = 400L),
            ),
            entries = listOf(entry(key = "netease:1", updatedAt = 500L)),
        )

        assertEquals(listOf("netease:2"), pruned.map { it.key })
    }

    @Test
    fun `artist and song with same text key do not collide`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "逃跑计划", kind = DISLIKE_KIND_SONG, updatedAt = 100L)),
            remote = listOf(entry(key = "逃跑计划", kind = DISLIKE_KIND_ARTIST, updatedAt = 100L)),
            deletions = emptyList(),
        )

        assertEquals(2, merged.size)
        assertEquals(
            setOf(DISLIKE_KIND_SONG, DISLIKE_KIND_ARTIST),
            merged.map { it.kind }.toSet()
        )
    }

    @Test
    fun `suppress used takes the larger value so skips are not refunded`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", suppressCount = 5, suppressUsed = 4, updatedAt = 100L)),
            remote = listOf(entry(key = "netease:1", suppressCount = 5, suppressUsed = 1, updatedAt = 200L)),
            deletions = emptyList(),
        )

        assertEquals(4, merged.single().suppressUsed)
    }

    @Test
    fun `blank key entries are dropped instead of polluting the list`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "", updatedAt = 100L)),
            remote = listOf(entry(key = "netease:1", updatedAt = 100L)),
            deletions = emptyList(),
        )

        assertEquals(listOf("netease:1"), merged.map { it.key })
    }

    @Test
    fun `stale high suppress used behind a tombstone does not leak into the revived entry`() {
        val merged = mergeDislikeEntries(
            local = listOf(
                entry(key = "netease:1", suppressCount = 5, suppressUsed = 2, updatedAt = 100L),
                entry(key = "netease:1", suppressCount = 5, suppressUsed = 0, updatedAt = 310L),
            ),
            remote = emptyList(),
            deletions = listOf(
                SyncDislikeDeletion(key = "netease:1", kind = DISLIKE_KIND_SONG, deletedAt = 200L)
            ),
        )

        assertEquals(0, merged.single().suppressUsed)
        assertEquals(310L, merged.single().updatedAtMs)
    }

    private fun entry(
        key: String,
        kind: String = DISLIKE_KIND_SONG,
        suppressCount: Int? = null,
        suppressUsed: Int = 0,
        blockUntilMs: Long? = null,
        permanent: Boolean = false,
        updatedAt: Long,
    ) = SyncDislikeEntry(
        key = key,
        kind = kind,
        suppressCount = suppressCount,
        suppressUsed = suppressUsed,
        blockUntilMs = blockUntilMs,
        permanent = permanent,
        createdAtMs = updatedAt,
        updatedAtMs = updatedAt,
    )
}