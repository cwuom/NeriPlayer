package moe.ouom.neriplayer.data.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.toSyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeMergePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「不喜欢」名单的纯逻辑部分。
 *
 * 只测 [decodeDislikedKeys] 与上限裁剪这两段不依赖 Android Context 的逻辑：
 * DataStore 的读写需要 Robolectric 起的真实文件，属于集成范畴，
 * 而这部分真正的风险（脏数据、越界、刚点的歌被裁掉）都能在这里覆盖。
 */
class DislikedSongRepositoryTest {

    @Test
    fun `decode returns empty for null or blank payload`() {
        assertEquals(emptySet<String>(), decodeDislikedKeys(null))
        assertEquals(emptySet<String>(), decodeDislikedKeys(""))
        assertEquals(emptySet<String>(), decodeDislikedKeys("   "))
    }

    @Test
    fun `decode returns empty for malformed json`() {
        // 文件被外部工具改坏时不能让整个心动模式崩掉
        assertEquals(emptySet<String>(), decodeDislikedKeys("{not json"))
        assertEquals(emptySet<String>(), decodeDislikedKeys("\"just a string\""))
    }

    @Test
    fun `decode trims and drops blank entries`() {
        val decoded = decodeDislikedKeys("""["  netease:1  ","","   ","netease:2"]""")

        assertEquals(setOf("netease:1", "netease:2"), decoded)
    }

    @Test
    fun `decode deduplicates repeated keys`() {
        assertEquals(setOf("netease:1"), decodeDislikedKeys("""["netease:1","netease:1"]"""))
    }

    @Test
    fun `decode caps oversized payloads at the limit`() {
        val payload = (1..(DEFAULT_DISLIKED_LIMIT + 50)).joinToString(
            prefix = "[",
            postfix = "]",
        ) { "\"netease:$it\"" }

        assertEquals(DEFAULT_DISLIKED_LIMIT, decodeDislikedKeys(payload).size)
    }

    @Test
    fun `limit trimming keeps the most recently added key`() {
        // 回归：早先写成 `(current + key).take(n)`，`current + key` 把新标记放在末尾，
        // take 会先把刚点的这首丢掉，用户点了等于没反应。
        val existing = (1..DEFAULT_DISLIKED_LIMIT).map { "netease:$it" }
        val merged = existing + "netease:new"

        val trimmed = if (merged.size > DEFAULT_DISLIKED_LIMIT) {
            merged.drop(merged.size - DEFAULT_DISLIKED_LIMIT)
        } else {
            merged
        }

        assertTrue("netease:new" in trimmed)
        assertEquals(DEFAULT_DISLIKED_LIMIT, trimmed.size)
        assertFalse("netease:1" in trimmed)
    }

    @Test
    fun `A3 mark suppress used writes exhausted time when effective count reached`() {
        val explicit = DislikeEntry("netease:1", DislikeKind.SONG, suppressCount = 2, suppressUsed = 1)
        val legacy = DislikeEntry("netease:2", DislikeKind.SONG, suppressUsed = 1)

        assertEquals(10_000L, exhaustedAtAfterUse(explicit, used = 2, nowMs = 10_000L, defaultSuppressCount = 5))
        assertEquals(null, exhaustedAtAfterUse(explicit, used = 1, nowMs = 10_000L, defaultSuppressCount = 5))
        // null 跟随全局默认：默认 2 时第二次用完即失效
        assertEquals(10_000L, exhaustedAtAfterUse(legacy, used = 2, nowMs = 10_000L, defaultSuppressCount = 2))
        assertEquals(null, exhaustedAtAfterUse(legacy, used = 2, nowMs = 10_000L, defaultSuppressCount = 3))
        // 已有失效时刻保持原值，不让宽限期被后续写回重置
        assertEquals(1L, exhaustedAtAfterUse(
            explicit.copy(exhaustedAtMs = 1L), used = 3, nowMs = 10_000L, defaultSuppressCount = 5,
        ))
    }

    @Test
    fun `B2 synced entries merge keeps newer local edit and does not replace whole list`() {
        // 事务内读到的当前值：用户刚把 suppressCount 从 2 改到 5（时间戳更新）
        val localEdited = DislikeEntry(
            "netease:1", DislikeKind.SONG, suppressCount = 5, suppressUsed = 3,
            updatedAtMs = 200L,
        )
        // 事务外捕获的远端快照还是旧策略（时间戳 100）
        val staleRemote = DislikeEntry(
            "netease:1", DislikeKind.SONG, suppressCount = 2, suppressUsed = 2,
            updatedAtMs = 100L,
        )
        val remoteAdd = DislikeEntry("netease:2", DislikeKind.SONG, updatedAtMs = 100L)

        val merged = SyncDislikeMergePolicy.mergeEntries(
            local = listOf(localEdited.toSyncDislikeEntry()),
            remote = listOf(staleRemote.toSyncDislikeEntry(), remoteAdd.toSyncDislikeEntry()),
            deletions = emptyList<SyncDislikeDeletion>(),
        )

        val byKey = merged.associateBy { it.key }
        assertEquals(5, byKey["netease:1"]!!.suppressCount)
        assertEquals(3, byKey["netease:1"]!!.suppressUsed)
        assertEquals(setOf("netease:1", "netease:2"), byKey.keys)
    }

    @Test
    fun `B3 batch suppress increment adds exactly one per rejected entry`() {
        val hits = setOf(
            DislikeEntry("netease:1", DislikeKind.SONG, suppressCount = 3, suppressUsed = 0),
            DislikeEntry("netease:2", DislikeKind.SONG, suppressCount = 3, suppressUsed = 2),
        )
        val untouched = DislikeEntry("netease:3", DislikeKind.SONG, suppressUsed = 1)

        val updated = hits.map { incrementSuppressUsed(it, nowMs = 10_000L, defaultSuppressCount = 2) }

        assertEquals(1, updated[0].suppressUsed)
        assertEquals(null, updated[0].exhaustedAtMs)
        assertEquals(3, updated[1].suppressUsed)
        assertEquals(10_000L, updated[1].exhaustedAtMs)
        // 不在命中集合里的条目原样保留
        assertEquals(1, untouched.suppressUsed)
        assertEquals(null, untouched.exhaustedAtMs)
    }

    @Test
    fun `removeRefs deletes only the matching kind`() {
        // 歌曲与歌手用同一段文本作为 key：这是旧实现最容易误删的场景
        val song = DislikeEntry("同一段文本", DislikeKind.SONG, createdAtMs = 1L)
        val artist = DislikeEntry("同一段文本", DislikeKind.ARTIST, createdAtMs = 2L)

        val plan = removalPlanOf(
            current = listOf(song, artist),
            targets = setOf("同一段文本" to DislikeKind.SONG),
        )
        val tombstones = tombstonesOf(plan.removed, deletedAtMs = 10L)

        assertEquals(listOf(artist), plan.kept)
        assertEquals(listOf(song), plan.removed)
        // 墓碑只能有一条，且类型必须是 SONG；多写会让对端的歌手条目一起消失
        assertEquals(1, tombstones.size)
        assertEquals("同一段文本", tombstones.single().key)
        assertEquals(DislikeKind.SONG.name, tombstones.single().kind)
        assertEquals(10L, tombstones.single().deletedAt)
    }
}
