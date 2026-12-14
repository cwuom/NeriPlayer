package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.heartbeat.DISLIKE_PURGE_GRACE_MS
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 管理页状态的纯逻辑部分：状态合成、编辑草稿、补拉元信息的判定与解析。 */
@OptIn(ExperimentalCoroutinesApi::class)
class HeartbeatDislikeViewModelTest {

    @Test
    fun `ui state drops selections that no longer exist`() {
        val kept = entry("netease:1")
        val state = buildUiState(
            entries = listOf(kept),
            template = DislikePolicyTemplate.DEFAULT,
            controls = DislikeListControls(),
            selection = setOf(kept.ref, "netease:gone" to DislikeKind.SONG),
            nowMs = NOW,
        )

        assertEquals(setOf(kept.ref), state.selection)
        assertTrue(state.allVisibleSelected)
    }

    @Test
    fun `draft keeps at least one limit when temporary`() {
        val temporary = DislikePolicyDraft().withPermanent(false)
        assertTrue(temporary.countEnabled)
        assertFalse(temporary.daysEnabled)
        // 关掉最后一项时换成另一项
        val swapped = temporary.withCountEnabled(false)
        assertFalse(swapped.countEnabled)
        assertTrue(swapped.daysEnabled)
        assertTrue(swapped.withDaysEnabled(false).countEnabled)
        val both = temporary.withDaysEnabled(true)
        assertFalse(both.withCountEnabled(false).countEnabled)
        assertTrue(both.withCountEnabled(false).daysEnabled)
    }

    @Test
    fun `draft converts to the template the repository stores`() {
        assertEquals(DislikePolicyTemplate.DEFAULT, DislikePolicyDraft().toTemplate())
        val draft = DislikePolicyDraft().withPermanent(false).withCount(5).withDaysEnabled(true).withDays(30)
        assertEquals(DislikePolicyTemplate(permanent = false, suppressCount = 5, blockDays = 30), draft.toTemplate())
        assertEquals(draft, DislikePolicyDraft.from(draft.toTemplate()))
    }

    @Test
    fun `draft values are clamped to the supported range`() {
        val draft = DislikePolicyDraft().withCount(99).withDays(0)
        assertEquals(DislikePolicyTemplate.MAX_SUPPRESS_COUNT, draft.count)
        assertEquals(DislikePolicyTemplate.MIN_BLOCK_DAYS, draft.days)
    }

    @Test
    fun `remaining days round up and never show zero`() {
        assertEquals(1, remainingDays(NOW + 1, NOW))
        assertEquals(2, remainingDays(NOW + DAY + 1, NOW))
        assertEquals(1, remainingDays(NOW - DAY, NOW))
    }

    @Test
    fun `days just saved are counted from the save and not from the last refresh`() = runTest {
        var now = NOW
        val entries = MutableStateFlow(listOf(entry("netease:1")))
        val states = mutableListOf<HeartbeatDislikeUiState>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            dislikeUiStateFlow(
                entries,
                flowOf(DislikePolicyTemplate.DEFAULT),
                flowOf(DislikeListControls()),
                flowOf(emptySet()),
                flowOf(Unit),
                clock = { now },
            ).toList(states)
        }

        now = NOW + 40_000L
        val until = now + 30 * DAY
        entries.value = listOf(entry("netease:1").copy(permanent = false, blockUntilMs = until))
        job.cancel()

        assertEquals(30, remainingDays(until, states.last().nowMs))
    }

    @Test
    fun `date progress starts from the last policy change`() {
        val half = entry("netease:1").copy(blockUntilMs = NOW + DAY, updatedAtMs = NOW - DAY)
        assertEquals(0.5f, dateProgress(half, NOW)!!, 0.001f)
        assertNull(dateProgress(entry("netease:2"), NOW))
    }

    @Test
    fun `purge countdown counts from the moment the entry stopped blocking`() {
        val expired = entry("netease:1").copy(blockUntilMs = NOW - DAY)
        assertEquals(1, daysUntilPurge(expired, NOW))
        val fresh = entry("netease:2").copy(suppressCount = 1, suppressUsed = 1, exhaustedAtMs = NOW)
        assertEquals((DISLIKE_PURGE_GRACE_MS / DAY).toInt(), daysUntilPurge(fresh, NOW))
    }

    @Test
    fun `only netease songs missing a name or cover are refreshed`() {
        assertTrue(entry("netease:1").needsDisplayRefresh())
        assertFalse(entry("netease:1").copy(title = "a", coverUrl = "https://x").needsDisplayRefresh())
        assertEquals(1L, entry("netease:1").neteaseSongIdOrNull())
        assertNull(entry("local:/a.flac").neteaseSongIdOrNull())
        assertNull(DislikeEntry("netease:1", DislikeKind.ARTIST).neteaseSongIdOrNull())
    }

    @Test
    fun `song detail payload maps to display info`() {
        val raw = """
            {"code":200,"songs":[
              {"id":186016,"name":"晴天","ar":[{"name":"周杰伦"}],"al":{"picUrl":"http://p1.music.126.net/a.jpg"}},
              {"id":0,"name":"ignored"},
              {"id":5,"name":"","ar":[]}
            ]}
        """.trimIndent()

        val parsed = parseSongDisplays(raw)

        assertEquals(setOf(186016L), parsed.keys)
        assertEquals("晴天", parsed.getValue(186016L).title)
        assertEquals("周杰伦", parsed.getValue(186016L).subtitle)
        assertEquals("https://p1.music.126.net/a.jpg", parsed.getValue(186016L).coverUrl)
        assertTrue(parseSongDisplays("""{"code":-462}""").isEmpty())
    }

    private fun entry(key: String) = DislikeEntry(key = key, kind = DislikeKind.SONG, createdAtMs = NOW)

    private companion object {
        const val NOW = 1_765_000_000_000L
        const val DAY = 24L * 60L * 60L * 1000L
    }
}
