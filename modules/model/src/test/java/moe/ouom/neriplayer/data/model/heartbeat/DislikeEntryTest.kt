package moe.ouom.neriplayer.data.model.heartbeat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DislikeEntry 的行为测试：拦截策略、互斥规则、失效判定。
 *
 * 全部是纯函数，直接构造条目调用，不依赖 Android 运行时。
 */
class DislikeEntryTest {

    @Test
    fun `permanent entry always blocks`() {
        val entry = DislikeEntry("netease:1", DislikeKind.SONG, permanent = true)

        assertTrue(entry.isBlockingAt(0L))
        assertTrue(entry.isBlockingAt(Long.MAX_VALUE / 2))
    }

    @Test
    fun `suppress entry blocks until used reaches count`() {
        val entry = DislikeEntry(
            "netease:1", DislikeKind.SONG,
            suppressCount = 3, suppressUsed = 2,
        )

        assertTrue(entry.isBlockingAt(0L))
        assertFalse(entry.copy(suppressUsed = 3).isBlockingAt(0L))
    }

    @Test
    fun `date block expires at deadline`() {
        val entry = DislikeEntry(
            "netease:1", DislikeKind.SONG,
            blockUntilMs = 5_000L,
        )

        assertTrue(entry.isBlockingAt(4_999L))
        assertFalse(entry.isBlockingAt(5_000L))
    }

    @Test
    fun `suppress and date block release when either is met`() {
        val entry = DislikeEntry(
            "netease:1", DislikeKind.SONG,
            suppressCount = 5, suppressUsed = 0,
            blockUntilMs = 1_000L,
        )

        // 抑制未用尽但日期已过 → 放行
        assertFalse(entry.isBlockingAt(2_000L))
        // 抑制用尽但日期未过 → 放行
        assertFalse(entry.copy(suppressUsed = 5).isBlockingAt(500L))
        // 两者都在生效 → 拦截
        assertTrue(entry.isBlockingAt(500L))
    }

    @Test
    fun `entry without policy follows global default`() {
        val entry = DislikeEntry("netease:1", DislikeKind.SONG)

        // 老迁移条目三策略字段全空，跟随全局默认次数
        assertTrue(entry.isBlockingAt(0L, defaultSuppressCount = 2))
        assertFalse(entry.isBlockingAt(0L, defaultSuppressCount = 0))
    }

    @Test
    fun `permanent entry never exhausted`() {
        val entry = DislikeEntry("netease:1", DislikeKind.SONG, permanent = true)

        assertFalse(entry.isExhaustedAt(Long.MAX_VALUE / 2, defaultSuppressCount = 2))
    }
}