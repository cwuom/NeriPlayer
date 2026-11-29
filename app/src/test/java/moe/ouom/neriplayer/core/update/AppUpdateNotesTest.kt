package moe.ouom.neriplayer.core.update

import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateNotesTest {

    @Test
    fun `hand written notes keep sections and drop the appended commit list`() {
        val body = """
            # NeriPlayer 91b1379e.11281532 更新日志

            对比上一版 `NeriPlayer-c8ecee1a.11221449`，共合入 32 个 PR。

            ### 📺 DLNA / UPnP 投送（#688，@Audiet0818）
            - 播放页新增 **DLNA** 投送，见 [文档](https://example.invalid)
            - 支持 `SetNextAVTransportURI`

            ### 💓 网易云心动模式（#558，@liaolon）
            - 随机按钮变为三档

            ## Commits
            - 91b1379e fix: something
        """.trimIndent()

        val sections = AppUpdateNotes.parse(body)

        assertEquals(
            listOf(
                AppUpdateNoteSection("", listOf("对比上一版 NeriPlayer-c8ecee1a.11221449，共合入 32 个 PR。")),
                AppUpdateNoteSection(
                    "📺 DLNA / UPnP 投送（#688，@Audiet0818）",
                    listOf("播放页新增 DLNA 投送，见 文档", "支持 SetNextAVTransportURI")
                ),
                AppUpdateNoteSection("💓 网易云心动模式（#558，@liaolon）", listOf("随机按钮变为三档"))
            ),
            sections
        )
        assertEquals(listOf("📺 DLNA / UPnP 投送", "💓 网易云心动模式"), AppUpdateNotes.headlines(sections))
    }

    @Test
    fun `generated notes fall back to the first changes as headlines`() {
        val body = """
            ## What's Changed
            * fix(player): keep cover round by @someone in https://github.com/cwuom/NeriPlayer/pull/761
            * feat: add casting by @other in https://github.com/cwuom/NeriPlayer/pull/688

            **Full Changelog**: https://github.com/cwuom/NeriPlayer/compare/a...b
        """.trimIndent()

        val headlines = AppUpdateNotes.headlines(AppUpdateNotes.parse(body), limit = 1)

        assertEquals(listOf("fix(player): keep cover round"), headlines)
        assertTrue(AppUpdateNotes.parse("").isEmpty())
    }

    @Test
    fun `automatic checks run only for an enabled release channel once per interval`() {
        val interval = AppUpdatePolicy.AUTOMATIC_CHECK_INTERVAL_MS
        val now = 10 * interval

        assertTrue(AppUpdatePolicy.shouldCheckAutomatically(true, AppUpdateChannel.Release, 0L, now))
        assertFalse(AppUpdatePolicy.shouldCheckAutomatically(false, AppUpdateChannel.Release, 0L, now))
        assertFalse(AppUpdatePolicy.shouldCheckAutomatically(true, AppUpdateChannel.Nightly, 0L, now))
        assertFalse(AppUpdatePolicy.shouldCheckAutomatically(true, AppUpdateChannel.Ci, 0L, now))
        assertFalse(AppUpdatePolicy.shouldCheckAutomatically(true, AppUpdateChannel.Release, now - interval + 1, now))
        // 系统时间被调回过去时不应永远等待
        assertTrue(AppUpdatePolicy.shouldCheckAutomatically(true, AppUpdateChannel.Release, now + 1, now))
    }

    @Test
    fun `prompts are only for release builds that were not skipped`() {
        val release = AppUpdateTestFixtures.candidate()

        assertTrue(AppUpdatePolicy.shouldPrompt(release, skippedBuildUuid = null))
        assertFalse(AppUpdatePolicy.shouldPrompt(release, skippedBuildUuid = release.buildUuid))
        assertFalse(AppUpdatePolicy.shouldPrompt(AppUpdateTestFixtures.candidate(AppUpdateChannel.Nightly), null))
    }
}
