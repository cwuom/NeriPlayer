package moe.ouom.neriplayer.data.model.heartbeat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 条目失效判定。
 *
 * 「失效」与「不再拦截」是同一件事的两种说法：用户看不到拦截效果了，
 * 条目就该从常规分类里退出。判定口径：
 * - 永久拉黑永不失效；
 * - 抑制次数用尽即失效，即使日期还剩很久；
 * - 日期到期即失效，即使抑制次数还剩很多；
 * - 两者都启用时任一失效即整体失效。
 */
class DislikeExpiryTest {

    @Test
    fun `permanent entry never expires`() {
        val entry = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 1,
            suppressUsed = 99,
            blockUntilMs = 1L,
            permanent = true,
        )

        assertFalse(entry.isExhaustedAt(nowMs = Long.MAX_VALUE / 4))
        assertNull(entry.expiredSinceMs(nowMs = Long.MAX_VALUE / 4))
    }

    @Test
    fun `suppress exhausted expires even when date block remains`() {
        val entry = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 3,
            suppressUsed = 3,
            blockUntilMs = 10_000_000L,
        )

        assertTrue(entry.isExhaustedAt(nowMs = 1_000L))
        assertNull(entry.expiredSinceMs(nowMs = 1_000L))
    }

    @Test
    fun `date expired expires even when suppress remains`() {
        val entry = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 5,
            suppressUsed = 0,
            blockUntilMs = 1_000L,
        )

        assertTrue(entry.isExhaustedAt(nowMs = 1_000L))
    }

    @Test
    fun `entry still blocking is not exhausted`() {
        val entry = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 5,
            suppressUsed = 1,
            blockUntilMs = 10_000L,
        )

        assertFalse(entry.isExhaustedAt(nowMs = 1_000L))
    }

    @Test
    fun `entry without policy never expires`() {
        val entry = DislikeEntry(key = "a", kind = DislikeKind.SONG, suppressUsed = 1)

        assertFalse(entry.isExhaustedAt(nowMs = 0L))
        assertFalse(entry.isExhaustedAt(nowMs = Long.MAX_VALUE))
    }

    @Test
    fun `exhausted timestamp uses date deadline when only date policy applies`() {
        val entry = DislikeEntry(key = "a", kind = DislikeKind.SONG, blockUntilMs = 5_000L)

        assertEquals(5_000L, entry.expiredSinceMs(nowMs = 9_000L))
    }

    @Test
    fun `exhausted timestamp prefers recorded marker`() {
        val entry = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 1,
            suppressUsed = 1,
            exhaustedAtMs = 3_000L,
        )

        assertEquals(3_000L, entry.expiredSinceMs(nowMs = 9_000L))
    }

    @Test
    fun `earliest expired condition sets the timestamp`() {
        val entry = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 1,
            suppressUsed = 1,
            exhaustedAtMs = 3_000L,
            blockUntilMs = 5_000L,
        )

        assertEquals(3_000L, entry.expiredSinceMs(nowMs = 4_000L))
        assertEquals(3_000L, entry.expiredSinceMs(nowMs = 6_000L))
        assertEquals(5_000L, entry.copy(exhaustedAtMs = 6_000L).expiredSinceMs(nowMs = 7_000L))
        assertEquals(5_000L, entry.copy(suppressUsed = 0).expiredSinceMs(nowMs = 7_000L))
    }

    @Test
    fun `active entry has no expired timestamp`() {
        val entry = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 5,
            suppressUsed = 0,
        )

        assertNull(entry.expiredSinceMs(nowMs = 1_000L))
    }

    @Test
    fun `automatic purge only removes entries expired for at least grace period`() {
        val now = 1_000L + 2L * MILLIS_PER_DAY
        // 仍处在宽限期内
        val justExpired = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            blockUntilMs = 1_001L,
        )
        // 恰好过了宽限期
        val longExpired = DislikeEntry(
            key = "b",
            kind = DislikeKind.SONG,
            blockUntilMs = 1_000L,
        )
        val active = DislikeEntry(
            key = "c",
            kind = DislikeKind.SONG,
            blockUntilMs = now + MILLIS_PER_DAY,
        )

        val survivors = purgeExpiredEntries(
            entries = listOf(justExpired, longExpired, active),
            nowMs = now,
        )

        assertEquals(setOf("a", "c"), survivors.map { it.key }.toSet())
    }

    @Test
    fun `effective updated time falls back to creation time when unrecorded`() {
        val legacy = DislikeEntry("a", DislikeKind.SONG, createdAtMs = 500L)

        assertEquals(500L, legacy.effectiveUpdatedAtMs())
    }

    @Test
    fun `effective updated time prefers recorded modification time`() {
        val entry = DislikeEntry(
            "a",
            DislikeKind.SONG,
            createdAtMs = 500L,
            updatedAtMs = 900L,
        )

        assertEquals(900L, entry.effectiveUpdatedAtMs())
    }

    @Test
    fun `touched refreshes modification time without changing other fields`() {
        val entry = DislikeEntry(
            "a",
            DislikeKind.SONG,
            suppressCount = 3,
            createdAtMs = 500L,
        )

        val touched = entry.touched(nowMs = 2_000L)

        assertEquals(2_000L, touched.updatedAtMs)
        assertEquals(entry.createdAtMs, touched.createdAtMs)
        assertEquals(entry.suppressCount, touched.suppressCount)
        assertEquals(entry.key, touched.key)
    }

    private companion object {
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
    }
}
