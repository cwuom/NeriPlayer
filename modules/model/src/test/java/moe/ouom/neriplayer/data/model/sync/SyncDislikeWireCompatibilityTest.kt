@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.model.sync

import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同步协议对「不喜欢名单」的兼容性。
 *
 * 关键约束：新增字段必须落在编号 20 之后，老版本读到不认识的编号会忽略，
 * 新版本读到缺失的编号取默认空列表。任何对 1~19 的改动都会让老客户端解析出错，
 * 所以这里用两份 schema 做交叉验证，覆盖「老写新读」与「新写老读」两个方向。
 */
class SyncDislikeWireCompatibilityTest {

    @Test
    fun `new field does not disturb legacy numbering`() {
        val current = SyncData(
            deviceId = "phone",
            dislikeEntries = listOf(SyncDislikeEntry(key = "netease:1", kind = "SONG")),
            dislikeDeletions = listOf(SyncDislikeDeletion(key = "netease:2", kind = "SONG", deletedAt = 5L)),
        )

        val legacy = ProtoBuf.decodeFromByteArray<LegacySyncDataOnly>(
            ProtoBuf.encodeToByteArray(current)
        )

        assertEquals("phone", legacy.deviceId)
        assertTrue(legacy.playlists.isEmpty())
    }

    @Test
    fun `legacy payload decodes with empty dislike lists`() {
        val legacy = LegacySyncDataOnly(deviceId = "tablet", playlists = emptyList())
        val decoded = ProtoBuf.decodeFromByteArray<SyncData>(
            ProtoBuf.encodeToByteArray(legacy)
        )

        assertEquals("tablet", decoded.deviceId)
        assertTrue(decoded.dislikeEntries.isEmpty())
        assertTrue(decoded.dislikeDeletions.isEmpty())
    }

    @Test
    fun `dislike entry round trips policy and display fields`() {
        val entry = SyncDislikeEntry(
            key = "artist:逃跑计划",
            kind = "ARTIST",
            suppressCount = 4,
            suppressUsed = 2,
            blockUntilMs = 1_700_000_000_000L,
            permanent = false,
            createdAtMs = 1_600_000_000_000L,
            updatedAtMs = 1_650_000_000_000L,
            title = "逃跑计划",
            subtitle = "歌手",
        )
        val data = SyncData(dislikeEntries = listOf(entry))

        val decoded = ProtoBuf.decodeFromByteArray<SyncData>(
            ProtoBuf.encodeToByteArray(data)
        ).dislikeEntries.single()

        assertEquals(entry, decoded)

        val displayFields = ProtoBuf.decodeFromByteArray<DislikeDisplayWireFields>(
            ProtoBuf.encodeToByteArray(entry)
        )
        assertEquals(DislikeDisplayWireFields("逃跑计划", "歌手"), displayFields)
    }

    @Test
    fun `legacy dislike entry bytes decode with absent display fields`() {
        val legacy = LegacySyncDislikeEntry("song:1", "ARTIST", 2, 1, 700L, true, 300L, 500L)
        val decoded = ProtoBuf.decodeFromByteArray<SyncDislikeEntry>(ProtoBuf.encodeToByteArray(legacy))

        assertEquals(legacy.key, decoded.key)
        assertEquals(legacy.kind, decoded.kind)
        assertEquals(legacy.suppressCount, decoded.suppressCount)
        assertEquals(legacy.suppressUsed, decoded.suppressUsed)
        assertEquals(legacy.blockUntilMs, decoded.blockUntilMs)
        assertEquals(legacy.permanent, decoded.permanent)
        assertEquals(legacy.createdAtMs, decoded.createdAtMs)
        assertEquals(legacy.updatedAtMs, decoded.updatedAtMs)
        assertNull(decoded.title)
        assertNull(decoded.subtitle)

        val newPayload = ProtoBuf.encodeToByteArray(decoded.copy(title = "title", subtitle = "subtitle"))
        assertEquals(legacy, ProtoBuf.decodeFromByteArray<LegacySyncDislikeEntry>(newPayload))
    }

    @Serializable
    private data class LegacySyncDislikeEntry(
        @ProtoNumber(1) val key: String = "",
        @ProtoNumber(2) val kind: String = DISLIKE_KIND_SONG,
        @ProtoNumber(3) val suppressCount: Int? = null,
        @ProtoNumber(4) val suppressUsed: Int = 0,
        @ProtoNumber(5) val blockUntilMs: Long? = null,
        @ProtoNumber(6) val permanent: Boolean = false,
        @ProtoNumber(7) val createdAtMs: Long = 0L,
        @ProtoNumber(8) val updatedAtMs: Long = 0L,
    )

    @Serializable
    private data class DislikeDisplayWireFields(
        @ProtoNumber(9) val title: String? = null,
        @ProtoNumber(10) val subtitle: String? = null,
    )

    /** 只声明到编号 19 的历史 schema，用来模拟老版本客户端。 */
    @Serializable
    private data class LegacySyncDataOnly(
        @ProtoNumber(1) val version: String = "2.0",
        @ProtoNumber(2) val deviceId: String = "",
        @ProtoNumber(3) val deviceName: String = "",
        @ProtoNumber(4) val lastModified: Long = 0L,
        @ProtoNumber(5) val playlists: List<String> = emptyList(),
        @ProtoNumber(19) val playlistUsageDeletions: List<String> = emptyList(),
    )
}
