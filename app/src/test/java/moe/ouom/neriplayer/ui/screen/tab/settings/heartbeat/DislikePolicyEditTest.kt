package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情面板里的策略互斥与换算。
 *
 * 三档策略的勾选规则集中在纯函数里，而不是散在 Compose 的点击回调中：
 * 互斥一旦判断错，用户就会看到「永久拉黑」与「抑制 5 次」同时勾上的
 * 自相矛盾状态，而这种错误在界面里很难靠肉眼发现。
 */
class DislikePolicyEditTest {

    @Test
    fun `enabling permanent clears suppress and date policies`() {
        val before = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 5,
            blockUntilMs = 1_000L,
        )

        val after = applyPermanentPolicy(before, enabled = true, nowMs = 2_000L)

        assertTrue(after.permanent)
        assertNull(after.suppressCount)
        assertNull(after.blockUntilMs)
        assertEquals(2_000L, after.updatedAtMs)
    }

    @Test
    fun `enabling suppress clears permanent but keeps date policy`() {
        val before = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            permanent = true,
            blockUntilMs = 1_000L,
        )

        val after = applySuppressPolicy(before, enabled = true, count = 3, nowMs = 2_000L)

        assertFalse(after.permanent)
        assertEquals(3, after.suppressCount)
        assertEquals(1_000L, after.blockUntilMs)
    }

    @Test
    fun `enabling date clears permanent but keeps suppress policy`() {
        val before = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            permanent = true,
            suppressCount = 4,
        )

        val after = applyDatePolicy(before, enabled = true, days = 5, nowMs = 2_000L)

        assertFalse(after.permanent)
        assertEquals(4, after.suppressCount)
        assertEquals(2_000L + 5L * MILLIS_PER_DAY, after.blockUntilMs)
    }

    @Test
    fun `disabling suppress keeps other policies intact`() {
        val before = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 5,
            blockUntilMs = 9_000L,
        )

        val after = applySuppressPolicy(before, enabled = false, count = 5, nowMs = 2_000L)

        assertNull(after.suppressCount)
        assertEquals(9_000L, after.blockUntilMs)
    }

    @Test
    fun `disabling date keeps suppress policy intact`() {
        val before = DislikeEntry(
            key = "a",
            kind = DislikeKind.SONG,
            suppressCount = 5,
            blockUntilMs = 9_000L,
        )

        val after = applyDatePolicy(before, enabled = false, days = 5, nowMs = 2_000L)

        assertEquals(5, after.suppressCount)
        assertNull(after.blockUntilMs)
    }

    @Test
    fun `suppress slider value is clamped to valid range`() {
        val base = DislikeEntry("a", DislikeKind.SONG)

        assertEquals(MAX_SUPPRESS_COUNT, applySuppressPolicy(base, true, 99, 0L).suppressCount)
        assertEquals(MIN_SUPPRESS_COUNT, applySuppressPolicy(base, true, -5, 0L).suppressCount)
    }

    @Test
    fun `date slider value is clamped to valid range`() {
        val base = DislikeEntry("a", DislikeKind.SONG)

        assertEquals(
            MAX_BLOCK_DAYS * MILLIS_PER_DAY,
            applyDatePolicy(base, true, 999, 0L).blockUntilMs,
        )
        assertEquals(
            MIN_BLOCK_DAYS * MILLIS_PER_DAY,
            applyDatePolicy(base, true, 0, 0L).blockUntilMs,
        )
    }

    @Test
    fun `editing an unchanged entry still refreshes modification time`() {
        val before = DislikeEntry("a", DislikeKind.SONG, suppressCount = 3, updatedAtMs = 100L)

        val after = applySuppressPolicy(before, enabled = true, count = 3, nowMs = 5_000L)

        assertEquals(5_000L, after.updatedAtMs)
    }

    private companion object {
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        const val MIN_SUPPRESS_COUNT = 1
        const val MAX_SUPPRESS_COUNT = 10
        const val MIN_BLOCK_DAYS = 1
        const val MAX_BLOCK_DAYS = 60
    }
}