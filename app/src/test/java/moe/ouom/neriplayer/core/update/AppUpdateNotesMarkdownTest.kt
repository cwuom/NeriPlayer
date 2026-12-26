package moe.ouom.neriplayer.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateNotesMarkdownTest {

    @Test
    fun `notes that came through a proxy keep their text and lose every link`() {
        val body = "# See https://a.example\n\n**[site](https://b.example)** #7\n\n- one @user\n  - [two](https://c.example)\n\n> https://d.example\n\n---\n\n`x`"

        val plain = AppUpdateNotesMarkdown.parse(body).withoutLinks()

        assertEquals(6, plain.size)
        assertTrue("Link" in AppUpdateNotesMarkdown.parse(body).toString())
        assertTrue(plain.toString(), "style=Link" !in plain.toString())
        val linked = (plain[1] as AppUpdateNoteBlock.Paragraph).content
        assertEquals("site #7", linked.text)
        assertEquals(listOf("site"), linked.styled(AppUpdateNoteStyle.Bold))
    }

    @Test
    fun `hand written notes keep headings nested lists and inline styles but drop the appendix`() {
        // 13a2b4b05.12061521 的完整日志曾被拍平成一列圆点，粗体、代码和子条目层级全部丢失
        val body = """
            # NeriPlayer 更新日志

            合并 `b8855dfd.12020034` 和 `13a2b4b05.12061521` 两个版本。

            ## ✨ 新功能

            - **应用内更新**（需要手动开启）：支持增量更新包 cwuom/NeriPlayer#766
              - 修复安装确认时的崩溃 #769
            - **歌单**：可从 `txt` / `csv` 导入自定义顺序 #755（@Iceblock0）

            ## Commits
            - 13a2b4b05 perf(download): fetch signed googlevideo ranges in parallel (#873)

            ## Build metadata
            - Build UUID: `92ad677a`
        """.trimIndent()

        val blocks = AppUpdateNotesMarkdown.parse(body)

        assertEquals(4, blocks.size)
        assertEquals(AppUpdateNoteBlock.Heading(1, AppUpdateNoteText("NeriPlayer 更新日志")), blocks[0])
        val preface = (blocks[1] as AppUpdateNoteBlock.Paragraph).content
        assertEquals("合并 b8855dfd.12020034 和 13a2b4b05.12061521 两个版本。", preface.text)
        assertEquals(listOf("b8855dfd.12020034", "13a2b4b05.12061521"), preface.styled(AppUpdateNoteStyle.Code))
        assertEquals(AppUpdateNoteBlock.Heading(2, AppUpdateNoteText("✨ 新功能")), blocks[2])

        val items = (blocks[3] as AppUpdateNoteBlock.ListBlock).also { assertEquals(null, it.start) }.items
        assertEquals(2, items.size)
        val update = (items[0][0] as AppUpdateNoteBlock.Paragraph).content
        assertEquals("应用内更新（需要手动开启）：支持增量更新包 cwuom/NeriPlayer#766", update.text)
        assertEquals(listOf("应用内更新"), update.styled(AppUpdateNoteStyle.Bold))
        assertEquals(
            listOf("cwuom/NeriPlayer#766" to "https://github.com/cwuom/NeriPlayer/issues/766"),
            update.links()
        )
        val nested = (items[0][1] as AppUpdateNoteBlock.ListBlock).items.single().single()
        val fix = (nested as AppUpdateNoteBlock.Paragraph).content
        assertEquals("修复安装确认时的崩溃 #769", fix.text)
        assertEquals(listOf("#769" to "https://github.com/cwuom/NeriPlayer/issues/769"), fix.links())

        val playlist = (items[1].single() as AppUpdateNoteBlock.Paragraph).content
        assertEquals(listOf("txt", "csv"), playlist.styled(AppUpdateNoteStyle.Code))
        assertEquals(
            listOf(
                "#755" to "https://github.com/cwuom/NeriPlayer/issues/755",
                "@Iceblock0" to "https://github.com/Iceblock0"
            ),
            playlist.links()
        )
    }

    @Test
    fun `generated notes link pull requests and contributors and hide the template comment`() {
        val body = """
            <!-- Release notes generated using configuration in .github/release.yml at master -->

            ## What's Changed
            * fix(update): summarize notes by @cwuom in https://github.com/cwuom/NeriPlayer/pull/850

            ## New Contributors
            * @Iceblock0 made their first contribution in https://github.com/cwuom/NeriPlayer/pull/755

            **Full Changelog**: https://github.com/cwuom/NeriPlayer/compare/a...b
        """.trimIndent()

        val blocks = AppUpdateNotesMarkdown.parse(body)

        assertEquals(
            listOf("What's Changed", "New Contributors"),
            blocks.filterIsInstance<AppUpdateNoteBlock.Heading>().map { it.content.text }
        )
        val change = blocks[1].firstListParagraph()
        assertEquals("fix(update): summarize notes by @cwuom in https://github.com/cwuom/NeriPlayer/pull/850", change.text)
        assertEquals(
            listOf(
                "@cwuom" to "https://github.com/cwuom",
                "https://github.com/cwuom/NeriPlayer/pull/850" to "https://github.com/cwuom/NeriPlayer/pull/850"
            ),
            change.links()
        )
        val changelog = (blocks.last() as AppUpdateNoteBlock.Paragraph).content
        assertEquals(listOf("Full Changelog"), changelog.styled(AppUpdateNoteStyle.Bold))
        assertEquals(
            listOf("https://github.com/cwuom/NeriPlayer/compare/a...b" to "https://github.com/cwuom/NeriPlayer/compare/a...b"),
            changelog.links()
        )
    }

    @Test
    fun `automatic links follow GitHub boundaries`() {
        val body = "见 https://example.org/install. 邮箱 a@b.com，abc#1 不算，" +
            "(https://example.org/a_(b)) 和 `#2` 也不算，[#3](https://example.org/x)"

        val content = (AppUpdateNotesMarkdown.parse(body).single() as AppUpdateNoteBlock.Paragraph).content

        assertEquals(
            listOf(
                "https://example.org/install" to "https://example.org/install",
                "https://example.org/a_(b)" to "https://example.org/a_(b)",
                "#3" to "https://example.org/x"
            ),
            content.links()
        )
    }

    @Test
    fun `links that are not http stay plain text`() {
        val body = "[打开](javascript:alert(1)) 和 [文档](docs/readme.md) 以及 <https://example.org>"

        val content = (AppUpdateNotesMarkdown.parse(body).single() as AppUpdateNoteBlock.Paragraph).content

        assertEquals("打开 和 文档 以及 https://example.org", content.text)
        assertEquals(listOf("https://example.org" to "https://example.org"), content.links())
    }

    @Test
    fun `other block types and line breaks render like GitHub`() {
        val body = """
            3. 第三步
            4. 第四步

            > 引用 *斜体*

            ```kotlin
            val x = 1
            ```

            ---

            ~~删除~~ 与 3~5 秒
            第二行<br>第三行

            ![截图](https://example.org/a.png)
        """.trimIndent()

        val blocks = AppUpdateNotesMarkdown.parse(body)

        assertEquals(
            AppUpdateNoteBlock.ListBlock(
                start = 3,
                items = listOf(listOf(paragraph("第三步")), listOf(paragraph("第四步")))
            ),
            blocks[0]
        )
        val quote = ((blocks[1] as AppUpdateNoteBlock.Quote).blocks.single() as AppUpdateNoteBlock.Paragraph).content
        assertEquals(listOf("斜体"), quote.styled(AppUpdateNoteStyle.Italic))
        assertEquals(AppUpdateNoteBlock.CodeBlock("val x = 1"), blocks[2])
        assertEquals(AppUpdateNoteBlock.Rule, blocks[3])
        val lines = (blocks[4] as AppUpdateNoteBlock.Paragraph).content
        assertEquals("删除 与 3~5 秒\n第二行\n第三行", lines.text)
        assertEquals(listOf("删除"), lines.styled(AppUpdateNoteStyle.Strikethrough))
        val image = (blocks[5] as AppUpdateNoteBlock.Paragraph).content
        assertEquals(listOf("截图" to "https://example.org/a.png"), image.links())
        assertEquals(6, blocks.size)
    }

    @Test
    fun `html blocks reference links bare images and indented code keep their text`() {
        val body = """
            <details>
            <summary>展开</summary>
            </details>

            [文档][docs] 按 <kbd>Ctrl</kbd> 打开 ![](http://example.org/a.png)

                ./gradlew test

            [docs]: http://example.org/docs
        """.trimIndent()

        val blocks = AppUpdateNotesMarkdown.parse(body)

        assertEquals(paragraph("展开"), blocks[0])
        val content = (blocks[1] as AppUpdateNoteBlock.Paragraph).content
        assertEquals("文档 按 Ctrl 打开 http://example.org/a.png", content.text)
        assertEquals(
            listOf(
                "文档" to "http://example.org/docs",
                "http://example.org/a.png" to "http://example.org/a.png"
            ),
            content.links()
        )
        assertEquals(AppUpdateNoteBlock.CodeBlock("./gradlew test"), blocks[2])
        assertEquals(3, blocks.size)
    }

    @Test
    fun `line breaks survive an html block and other html whitespace collapses`() {
        // 以单独一行 <br> 开头时整段都是 HTML 块，换行曾随标签一起被删掉
        val body = "<br>\n第一行<br>第二行\n<b>粗</b>\n  体"

        assertEquals(listOf(paragraph("第一行\n第二行 粗 体")), AppUpdateNotesMarkdown.parse(body))
    }

    @Test
    fun `uppercase schemes are linked and opened in lowercase`() {
        val body = "见 HTTPS://example.org/help 或 [文档](HTTP://example.org/docs)"

        val content = (AppUpdateNotesMarkdown.parse(body).single() as AppUpdateNoteBlock.Paragraph).content

        assertEquals(
            listOf(
                "HTTPS://example.org/help" to "https://example.org/help",
                "文档" to "http://example.org/docs"
            ),
            content.links()
        )
    }

    @Test
    fun `empty notes and notes with only the appendix have no blocks`() {
        assertTrue(AppUpdateNotesMarkdown.parse("").isEmpty())
        assertTrue(AppUpdateNotesMarkdown.parse("## Commits\n- 13a2b4b05 fix: something").isEmpty())
    }

    private fun paragraph(text: String) = AppUpdateNoteBlock.Paragraph(AppUpdateNoteText(text))

    private fun AppUpdateNoteBlock.firstListParagraph(): AppUpdateNoteText =
        ((this as AppUpdateNoteBlock.ListBlock).items.first().first() as AppUpdateNoteBlock.Paragraph).content

    private fun AppUpdateNoteText.styled(style: AppUpdateNoteStyle) =
        spans.filter { it.style == style }.map { text.substring(it.start, it.end) }

    private fun AppUpdateNoteText.links() =
        spans.filter { it.style == AppUpdateNoteStyle.Link }.map { text.substring(it.start, it.end) to it.url }
}
