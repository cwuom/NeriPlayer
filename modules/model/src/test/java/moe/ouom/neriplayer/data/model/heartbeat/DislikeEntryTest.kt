package moe.ouom.neriplayer.data.model.heartbeat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「不喜欢」条目策略判定的单元测试。
 *
 * 覆盖三条策略路径与互斥规则：
 * - 永久拉黑：任何时刻都拦截
 * - 抑制次数：用尽前拦截，用尽后放行
 * - 日期拉黑：截止时刻前拦截，到点放行
 * - 抑制与日期并存：任一条件满足即放行
 */
class DislikeEntryTest {

    @Test
    fun `permanent entry always blocks`() {
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            permanent = true,
            createdAtMs = 0L,
        )
        assertTrue(entry.isBlockingAt(1_000_000L))
        assertTrue(entry.isBlockingAt(Long.MAX_VALUE / 2))
    }

    @Test
    fun `suppress entry blocks until used reaches limit`() {
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            suppressCount = 3,
            suppressUsed = 2,
            createdAtMs = 0L,
        )
        assertTrue(entry.isBlockingAt(0L))
        assertFalse(entry.copy(suppressUsed = 3).isBlockingAt(0L))
    }

    @Test
    fun `date block expires after deadline`() {
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            blockUntilMs = 5_000L,
            createdAtMs = 0L,
        )
        assertTrue(entry.isBlockingAt(4_999L))
        assertFalse(entry.isBlockingAt(5_000L))
    }

    @Test
    fun `suppress and date block release on either condition met`() {
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            suppressCount = 5,
            suppressUsed = 0,
            blockUntilMs = 1_000L,
            createdAtMs = 0L,
        )
        // 抑制未用尽，但日期已过期：放行
        assertFalse(entry.isBlockingAt(2_000L))
        // 抑制已用尽，日期未过期：放行
        assertFalse(entry.copy(suppressUsed = 5).isBlockingAt(500L))
        // 两者都仍在生效：拦截
        assertTrue(entry.isBlockingAt(500L))
    }

    @Test
    fun `entry with no policy always blocks`() {
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            createdAtMs = 0L,
        )
        assertTrue(entry.isBlockingAt(0L))
        assertTrue(entry.copy(suppressUsed = 10).isBlockingAt(Long.MAX_VALUE))
    }

    @Test
    fun `release marker is distinct from the number of skips`() {
        val entry = DislikeEntry("song", DislikeKind.SONG, suppressCount = 2, suppressUsed = 1)
        val exhausted = entry.copy(suppressUsed = 2)
        val announced = entry.copy(suppressUsed = 3)
        val unlimited = announced.copy(suppressCount = null)

        assertFalse(entry.countExhausted)
        assertTrue(exhausted.countExhausted)
        assertFalse(exhausted.releaseAnnounced)
        assertTrue(announced.countExhausted)
        assertTrue(announced.releaseAnnounced)
        assertEquals(2, announced.skippedCount)
        assertFalse(unlimited.countExhausted)
        assertFalse(unlimited.releaseAnnounced)
        assertEquals(3, unlimited.skippedCount)
    }

    @Test
    fun `artist entry follows the same policy rules as song entry`() {
        val permanentArtist = DislikeEntry(
            key = "artist:逃跑计划",
            kind = DislikeKind.ARTIST,
            permanent = true,
            createdAtMs = 0L,
        )
        assertTrue(permanentArtist.isBlockingAt(1_000L))

        val suppressArtist = DislikeEntry(
            key = "artist:逃跑计划",
            kind = DislikeKind.ARTIST,
            suppressCount = 2,
            suppressUsed = 1,
            createdAtMs = 0L,
        )
        assertTrue(suppressArtist.isBlockingAt(1_000L))
        assertFalse(suppressArtist.copy(suppressUsed = 2).isBlockingAt(1_000L))
    }
}
