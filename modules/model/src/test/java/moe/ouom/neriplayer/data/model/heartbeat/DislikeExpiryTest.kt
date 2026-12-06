package moe.ouom.neriplayer.data.model.heartbeat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 失效判定与自动清理的测试。
 *
 * 覆盖三块：isExhaustedAt 的正反判定、expiredSinceMs 的取值优先级、
 * purgeExpiredEntries 的宽限期行为（不满宽限期绝不清理）。
 */
class DislikeExpiryTest {

    private companion object {
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
    }

    @Test
    fun `suppress exhausted entry is expired`() {
        val entry = DislikeEntry(
            "a", DislikeKind.SONG,
            suppressCount = 2, suppressUsed = 2,
        )

        assertTrue(entry.isExhaustedAt(0L, defaultSuppressCount = 0))
    }

    @Test
    fun `date expired entry is expired`() {
        val entry = DislikeEntry("a", DislikeKind.SONG, blockUntilMs = 1_000L)

        assertTrue(entry.isExhaustedAt(2_000L, defaultSuppressCount = 0))
        assertFalse(entry.isExhaustedAt(500L, defaultSuppressCount = 0))
    }

    @Test
    fun `suppress and date combined expire when either met`() {
        val entry = DislikeEntry(
            "a", DislikeKind.SONG,
            suppressCount = 5, suppressUsed = 5,
            blockUntilMs = 10_000L,
        )

        // 抑制用尽（即使日期还在）→ 失效
        assertTrue(entry.isExhaustedAt(1_000L, defaultSuppressCount = 0))
        // 日期到期（即使抑制没用完）→ 失效
        val notUsed = entry.copy(suppressUsed = 0)
        assertTrue(notUsed.isExhaustedAt(10_000L, defaultSuppressCount = 0))
    }

    @Test
    fun `permanent entry is never expired`() {
        val entry = DislikeEntry("a", DislikeKind.SONG, permanent = true)

        assertFalse(entry.isExhaustedAt(Long.MAX_VALUE / 2, defaultSuppressCount = 0))
    }

    @Test
    fun `legacy entry without policy follows default count`() {
        val entry = DislikeEntry("a", DislikeKind.SONG)

        // 全局默认 2、未用 → 生效中
        assertFalse(entry.isExhaustedAt(0L, defaultSuppressCount = 2))
        // 全局默认 0（未启用）→ 失效
        assertTrue(entry.isExhaustedAt(0L, defaultSuppressCount = 0))
    }

    @Test
    fun `expiredSinceMs prefers recorded exhaustedAt`() {
        val recorded = 5_000L
        val entry = DislikeEntry(
            "a", DislikeKind.SONG,
            suppressCount = 1, suppressUsed = 1,
            exhaustedAtMs = recorded,
        )

        assertEquals(recorded, entry.expiredSinceMs(6_000L, defaultSuppressCount = 0))
    }

    @Test
    fun `expiredSinceMs falls back to blockUntil for date expiry`() {
        val until = 5_000L
        val entry = DislikeEntry("a", DislikeKind.SONG, blockUntilMs = until)

        assertEquals(until, entry.expiredSinceMs(6_000L, defaultSuppressCount = 0))
    }

    @Test
    fun `expiredSinceMs is null when still blocking`() {
        val entry = DislikeEntry(
            "a", DislikeKind.SONG,
            suppressCount = 5, suppressUsed = 1,
            blockUntilMs = 10_000L,
        )

        assertNull(entry.expiredSinceMs(1_000L, defaultSuppressCount = 0))
    }

    @Test
    fun `purge keeps entries within grace period`() {
        val now = 10L * MILLIS_PER_DAY
        val justExpired = DislikeEntry(
            "a", DislikeKind.SONG,
            blockUntilMs = now - 1L * MILLIS_PER_DAY,
        )

        val survivors = purgeExpiredEntries(
            listOf(justExpired),
            nowMs = now,
            defaultSuppressCount = 0,
        )

        assertEquals(listOf("a"), survivors.map { it.key })
    }

    @Test
    fun `purge removes entries past grace period`() {
        val now = 10L * MILLIS_PER_DAY
        val longExpired = DislikeEntry(
            "a", DislikeKind.SONG,
            blockUntilMs = now - 3L * MILLIS_PER_DAY,
        )

        val survivors = purgeExpiredEntries(
            listOf(longExpired),
            nowMs = now,
            defaultSuppressCount = 0,
        )

        assertTrue(survivors.isEmpty())
    }

    @Test
    fun `purge never removes permanent entries`() {
        val now = 10L * MILLIS_PER_DAY
        val permanent = DislikeEntry("a", DislikeKind.SONG, permanent = true)

        val survivors = purgeExpiredEntries(
            listOf(permanent),
            nowMs = now,
            defaultSuppressCount = 0,
        )

        assertEquals(listOf("a"), survivors.map { it.key })
    }

    @Test
    fun `touched refreshes updatedAt only`() {
        val entry = DislikeEntry(
            "a", DislikeKind.SONG,
            suppressCount = 3,
            createdAtMs = 100L,
            updatedAtMs = 0L,
        )
        val touched = entry.touched(nowMs = 999L)

        assertEquals(999L, touched.updatedAtMs)
        assertEquals(100L, touched.createdAtMs)
        assertEquals(3, touched.suppressCount)
    }
}