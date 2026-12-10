package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** C3：默认值调整的受影响条目数必须在全量条目上统计，不能只看可见行。 */
class HeartbeatDislikeViewModelTest {

    @Test
    fun `C3 count exceeding suppress uses all entries including hidden ones`() {
        val affectedHidden = DislikeEntry(
            "netease:hidden", DislikeKind.SONG, suppressUsed = 3,
        )
        val unaffectedExplicit = DislikeEntry(
            "netease:explicit", DislikeKind.SONG, suppressCount = 10, suppressUsed = 9,
        )
        val unaffectedPermanent = DislikeEntry(
            "netease:perm", DislikeKind.SONG, permanent = true,
        )
        val affectedVisible = DislikeEntry(
            "netease:visible", DislikeKind.SONG, suppressUsed = 2,
        )

        // 只有 hidden + visible 两条跟随默认值的会被新默认值 1 判失效；
        // 显式次数与永久拉黑不受影响。即使 UI 只显示 visible 一条，计数也要是 2。
        val count = countEntriesExceedingSuppressIn(
            entries = listOf(affectedHidden, unaffectedExplicit, unaffectedPermanent, affectedVisible),
            newDefault = 1,
            nowMs = 1_000L,
        )

        assertEquals(2, count)
    }
}