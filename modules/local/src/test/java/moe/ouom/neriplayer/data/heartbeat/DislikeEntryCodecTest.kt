package moe.ouom.neriplayer.data.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.sync.DISLIKE_MAX_SONG_ENTRIES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「不喜欢」名单 v2 编解码的纯逻辑测试。
 *
 * 与既有 [DislikedSongRepositoryTest] 同一思路：DataStore 的落盘属于集成范畴，
 * 真正的风险在数据结构迁移、脏数据兜底与上限裁剪，都能在这里覆盖。
 */
class DislikeEntryCodecTest {

    @Test
    fun `v2 payload round trips all policy fields`() {
        val entries = listOf(
            DislikeEntry(
                key = "netease:1",
                kind = DislikeKind.SONG,
                suppressCount = 5,
                suppressUsed = 2,
                blockUntilMs = 1_700_000_000_000L,
                permanent = false,
                createdAtMs = 1_690_000_000_000L,
                updatedAtMs = 1_690_000_000_001L,
                exhaustedAtMs = 1_700_000_000_001L,
                title = "Title",
                subtitle = "Artist",
                coverUrl = "Cover",
            ),
            DislikeEntry(
                key = "artist:逃跑计划",
                kind = DislikeKind.ARTIST,
                permanent = true,
                createdAtMs = 1_690_000_000_001L,
            ),
        )

        assertEquals(entries, decodeDislikeEntries(encodeDislikeEntries(entries), rawV1 = null))
    }

    @Test
    fun `v1 string list migrates to permanent entries in original order`() {
        val rawV1 = """["netease:1","","  netease:2  "]"""

        val migrated = decodeDislikeEntries(rawV2 = null, rawV1 = rawV1)

        assertEquals(listOf("netease:1", "netease:2"), migrated.map { it.key })
        assertTrue(migrated.all { it.kind == DislikeKind.SONG })
        assertTrue(migrated.all { it.permanent })
        assertEquals(listOf(0L, 2L), migrated.map { it.createdAtMs })
        assertEquals(listOf(0L, 2L), migrated.map { it.updatedAtMs })
    }

    @Test
    fun `v2 payload wins over v1 and does not duplicate`() {
        val rawV2 = encodeDislikeEntries(
            listOf(DislikeEntry("netease:9", DislikeKind.SONG, permanent = true))
        )

        val decoded = decodeDislikeEntries(rawV2 = rawV2, rawV1 = """["netease:1"]""")

        assertEquals(1, decoded.size)
        assertEquals("netease:9", decoded.single().key)
    }

    @Test
    fun `malformed v2 falls back to v1 instead of wiping the list`() {
        val decoded = decodeDislikeEntries(rawV2 = "{broken", rawV1 = """["netease:1"]""")

        assertEquals(listOf("netease:1"), decoded.map { it.key })
    }

    @Test
    fun `both payloads malformed yields empty list without throwing`() {
        assertTrue(decodeDislikeEntries(rawV2 = "{broken", rawV1 = "also broken").isEmpty())
        assertTrue(decodeDislikeEntries(rawV2 = null, rawV1 = null).isEmpty())
    }

    @Test
    fun `trimming drops the oldest entries and keeps newest`() {
        val entries = (1..(DISLIKE_MAX_SONG_ENTRIES + 3)).map { index ->
            DislikeEntry("netease:$index", DislikeKind.SONG, createdAtMs = index.toLong())
        }

        val trimmed = evictionOf(entries).first

        assertEquals(DISLIKE_MAX_SONG_ENTRIES, trimmed.size)
        assertFalse(trimmed.any { it.key == "netease:1" })
        assertTrue(trimmed.any { it.key == "netease:${DISLIKE_MAX_SONG_ENTRIES + 3}" })
    }

    @Test
    fun `trimming leaves list untouched when under limit`() {
        val entries = listOf(DislikeEntry("netease:1", DislikeKind.SONG, createdAtMs = 1L))

        assertEquals(entries, evictionOf(entries).first)
    }

    @Test
    fun `A1 adding N plus one entry evicts oldest keeps newest and leaves others intact`() {
        val existing = (1..DISLIKE_MAX_SONG_ENTRIES).map { index ->
            DislikeEntry("netease:$index", DislikeKind.SONG, createdAtMs = index.toLong())
        }
        val newest = DislikeEntry(
            "netease:new",
            DislikeKind.SONG,
            createdAtMs = (DISLIKE_MAX_SONG_ENTRIES + 1).toLong(),
        )
        // 与仓库 toggle 中一致的声明顺序：(kept, evicted)
        val (kept, evicted) = evictionOf(existing + newest)

        assertEquals(DISLIKE_MAX_SONG_ENTRIES, kept.size)
        assertEquals(listOf("netease:1"), evicted.map { it.key })
        assertEquals("netease:new", kept.last().key)
        assertEquals(
            (2..DISLIKE_MAX_SONG_ENTRIES).map { "netease:$it" },
            kept.dropLast(1).map { it.key },
        )
    }
}
