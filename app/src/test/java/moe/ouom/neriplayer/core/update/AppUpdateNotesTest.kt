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
                AppUpdateNoteSection("", listOf(prose("对比上一版 NeriPlayer-c8ecee1a.11221449，共合入 32 个 PR。"))),
                AppUpdateNoteSection(
                    "📺 DLNA / UPnP 投送（#688，@Audiet0818）",
                    bullets("播放页新增 DLNA 投送，见 文档", "支持 SetNextAVTransportURI")
                ),
                AppUpdateNoteSection("💓 网易云心动模式（#558，@liaolon）", bullets("随机按钮变为三档"))
            ),
            sections
        )
        assertEquals(
            AppUpdateNoteSummary(listOf("📺 DLNA / UPnP 投送", "💓 网易云心动模式"), hiddenCount = 0),
            AppUpdateNotes.summarize(sections)
        )
    }

    @Test
    fun `generated notes fall back to the first changes and count the rest`() {
        val body = """
            ## What's Changed
            * fix(player): keep cover round by @someone in https://github.com/cwuom/NeriPlayer/pull/761
            * feat: add casting by @other in https://github.com/cwuom/NeriPlayer/pull/688

            **Full Changelog**: https://github.com/cwuom/NeriPlayer/compare/a...b
        """.trimIndent()

        val summary = AppUpdateNotes.summarize(AppUpdateNotes.parse(body), limit = 1)

        assertEquals(AppUpdateNoteSummary(listOf("fix(player): keep cover round"), hiddenCount = 1), summary)
        assertTrue(AppUpdateNotes.parse("").isEmpty())
    }

    @Test
    fun `generated notes with new contributors summarize changes instead of template headings`() {
        // b8855dfd.12020034 的弹窗曾只显示 What's Changed 和 New Contributors 两个模板标题
        val body = """
            ## What’s Changed
            * fix(playback): fall back when SAF grants are lost by @cwuom in https://github.com/cwuom/NeriPlayer/pull/756
            * perf(startup): add baseline profiles by @cwuom in https://github.com/cwuom/NeriPlayer/pull/754
            * docs: add Turkish README translation by @Burakceliks in https://github.com/cwuom/NeriPlayer/pull/758

            ## New Contributors
            * @Burakceliks made their first contribution in https://github.com/cwuom/NeriPlayer/pull/758

            **Full Changelog**: https://github.com/cwuom/NeriPlayer/compare/a...b

            ## Commits
            - b8855dfd fix(widget): improve sizing (#782)
        """.trimIndent()

        val sections = AppUpdateNotes.parse(body)

        assertEquals(
            listOf(
                AppUpdateNoteSection(
                    "",
                    bullets(
                        "fix(playback): fall back when SAF grants are lost",
                        "perf(startup): add baseline profiles",
                        "docs: add Turkish README translation"
                    )
                ),
                AppUpdateNoteSection("New Contributors", bullets("@Burakceliks made their first contribution"))
            ),
            sections
        )
        assertEquals(
            AppUpdateNoteSummary(
                listOf("fix(playback): fall back when SAF grants are lost", "perf(startup): add baseline profiles"),
                hiddenCount = 1
            ),
            AppUpdateNotes.summarize(sections, limit = 2)
        )
    }

    @Test
    fun `plain links in hand written notes are kept`() {
        // 只有生成式条目末尾的 PR 链接才去掉，手写条目里的普通链接要保留
        val sections = AppUpdateNotes.parse("- Installation instructions in https://example.org/install")

        assertEquals(
            listOf(AppUpdateNoteSection("", bullets("Installation instructions in https://example.org/install"))),
            sections
        )
    }

    @Test
    fun `authors and links outside GitHub pull request entries are kept`() {
        val body = """
            - Installation instructions by @alice in https://example.org/install
            - @bob made their first contribution in https://example.org/welcome
        """.trimIndent()

        assertEquals(
            AppUpdateNoteSummary(
                listOf(
                    "Installation instructions by @alice in https://example.org/install",
                    "@bob made their first contribution in https://example.org/welcome"
                ),
                hiddenCount = 0
            ),
            AppUpdateNotes.summarize(AppUpdateNotes.parse(body))
        )
    }

    @Test
    fun `untitled changes before titled sections stay in the summary but the preface does not`() {
        val body = """
            对比上一版，共合入 3 个 PR。
            - 修复启动时偶发闪退
            ### 📺 DLNA 投送（#688）
            - 新增投送
            ### 💓 网易云心动模式（#558）
            - 随机按钮变为三档
        """.trimIndent()

        assertEquals(
            AppUpdateNoteSummary(listOf("修复启动时偶发闪退", "📺 DLNA 投送"), hiddenCount = 1),
            AppUpdateNotes.summarize(AppUpdateNotes.parse(body), limit = 2)
        )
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

    private fun bullets(vararg texts: String) = texts.map { AppUpdateNoteItem(it, bullet = true) }

    private fun prose(text: String) = AppUpdateNoteItem(text, bullet = false)
}
