package moe.ouom.neriplayer.core.player.heartbeat

import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeBlockingRule
import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeTarget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T13 A1：只验证「最后一次放行」的提示判定，不碰网络与仓库。
 *
 * 提示必须满足两个条件：条目确实靠抑制次数拦截，且本次使用后累计次数达到上限。
 * 纯日期条目、以及还没到上限的放行都不能提示，否则会在每次推荐时误弹。
 */
class OfficialHeartbeatSourceTest {

    @Test
    fun `notifies when the last allowed use reaches the limit`() {
        val rule = rule(suppressCount = 3, suppressUsed = 2)

        assertTrue(shouldNotifySuppressExhausted(rule, retryLimit = 3))
    }

    @Test
    fun `does not notify before the last allowed use`() {
        val rule = rule(suppressCount = 3, suppressUsed = 1)

        assertFalse(shouldNotifySuppressExhausted(rule, retryLimit = 3))
    }

    @Test
    fun `does not notify for a date-only entry`() {
        val rule = rule(blockUntilMs = 10_000L)

        assertFalse(shouldNotifySuppressExhausted(rule, retryLimit = 2))
    }

    @Test
    fun `notifies for a legacy entry following the global default`() {
        val rule = rule(suppressUsed = 1)

        assertTrue(shouldNotifySuppressExhausted(rule, retryLimit = 2))
    }

    /** 测试替身：只承载提示判定需要的字段。 */
    private data class TestRule(
        override val key: String = "netease:1",
        override val target: DislikeTarget = DislikeTarget.SONG,
        override val suppressCount: Int? = null,
        override val suppressUsed: Int = 0,
        override val blockUntilMs: Long? = null,
        override val permanent: Boolean = false,
    ) : DislikeBlockingRule

    private fun rule(
        suppressCount: Int? = null,
        suppressUsed: Int = 0,
        blockUntilMs: Long? = null,
    ) = TestRule(
        suppressCount = suppressCount,
        suppressUsed = suppressUsed,
        blockUntilMs = blockUntilMs,
    )
}