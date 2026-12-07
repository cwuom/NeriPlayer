package moe.ouom.neriplayer.core.player.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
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
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            suppressCount = 3,
            suppressUsed = 2,
            createdAtMs = 0L,
        )

        assertTrue(shouldNotifySuppressExhausted(entry, retryLimit = 3))
    }

    @Test
    fun `does not notify before the last allowed use`() {
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            suppressCount = 3,
            suppressUsed = 1,
            createdAtMs = 0L,
        )

        assertFalse(shouldNotifySuppressExhausted(entry, retryLimit = 3))
    }

    @Test
    fun `does not notify for a date-only entry`() {
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            blockUntilMs = 10_000L,
            createdAtMs = 0L,
        )

        assertFalse(shouldNotifySuppressExhausted(entry, retryLimit = 2))
    }

    @Test
    fun `notifies for a legacy entry following the global default`() {
        val entry = DislikeEntry(
            key = "netease:1",
            kind = DislikeKind.SONG,
            suppressUsed = 1,
            createdAtMs = 0L,
        )

        assertTrue(shouldNotifySuppressExhausted(entry, retryLimit = 2))
    }
}
