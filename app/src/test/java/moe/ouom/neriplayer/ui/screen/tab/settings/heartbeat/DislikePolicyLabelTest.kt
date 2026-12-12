package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 行内策略标签的格式化。
 *
 * 标签是用户扫一眼判断「这首歌到底被怎么处理了」的唯一线索，
 * 因此单独抽成纯函数并逐个组合覆盖，避免在 Compose 里拼字符串导致分支遗漏。
 *
 * 文案通过 [PolicyLabelStrings] 注入，测试用固定的中文串，
 * 与 zh 资源里的格式一致，UI 那边换成资源后照样走这段逻辑。
 */
class DislikePolicyLabelTest {

    @Test
    fun `suppress only label shows count`() {
        val entry = DislikeEntry("a", DislikeKind.SONG, suppressCount = 5)

        assertEquals("抑制5次", policyLabelOf(entry, 0L, STRINGS))
    }

    @Test
    fun `date block only label shows days`() {
        val now = 0L
        val entry = DislikeEntry(
            "a",
            DislikeKind.SONG,
            blockUntilMs = now + 5L * MILLIS_PER_DAY,
        )

        assertEquals("拉黑5天", policyLabelOf(entry, now, STRINGS))
    }

    @Test
    fun `suppress and date combine with separator dot`() {
        val now = 0L
        val entry = DislikeEntry(
            "a",
            DislikeKind.SONG,
            suppressCount = 5,
            blockUntilMs = now + 5L * MILLIS_PER_DAY,
        )

        assertEquals("抑制5次·拉黑5天", policyLabelOf(entry, now, STRINGS))
    }

    @Test
    fun `permanent label wins over other policies`() {
        val now = 0L
        val entry = DislikeEntry(
            "a",
            DislikeKind.SONG,
            suppressCount = 5,
            blockUntilMs = now + 5L * MILLIS_PER_DAY,
            permanent = true,
        )

        assertEquals("永久拉黑", policyLabelOf(entry, now, STRINGS))
    }

    @Test
    fun `expired date block is not shown`() {
        val now = 10_000L
        val entry = DislikeEntry("a", DislikeKind.SONG, blockUntilMs = 5_000L)

        assertEquals("", policyLabelOf(entry, now, STRINGS))
    }

    @Test
    fun `entry without policy shows empty label`() {
        val entry = DislikeEntry("a", DislikeKind.SONG)

        assertEquals("", policyLabelOf(entry, 0L, STRINGS))
    }

    @Test
    fun `partial day rounds up so one second left does not display zero`() {
        val now = 0L
        val entry = DislikeEntry("a", DislikeKind.SONG, blockUntilMs = 1_000L)

        assertEquals("拉黑1天", policyLabelOf(entry, now, STRINGS))
    }

    @Test
    fun `strings are taken from injected bundle so locale can change`() {
        val entry = DislikeEntry("a", DislikeKind.SONG, suppressCount = 3)
        val english = PolicyLabelStrings(
            permanent = "Permanent",
            suppressFormat = "Skip %d×",
            blockFormat = "Block %d d",
            separator = " · ",
        )

        assertEquals("Skip 3×", policyLabelOf(entry, 0L, english))
    }

    private companion object {
        val STRINGS = PolicyLabelStrings(
            permanent = "永久拉黑",
            suppressFormat = "抑制%d次",
            blockFormat = "拉黑%d天",
            separator = "·",
        )
    }
}