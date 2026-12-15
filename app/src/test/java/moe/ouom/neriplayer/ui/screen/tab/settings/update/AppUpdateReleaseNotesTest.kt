package moe.ouom.neriplayer.ui.screen.tab.settings.update

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.update.AppUpdateNoteSpan
import moe.ouom.neriplayer.core.update.AppUpdateNoteStyle
import moe.ouom.neriplayer.core.update.AppUpdateNoteText
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppUpdateReleaseNotesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `expanded notes render markdown structure instead of a flat bullet list`() {
        render()

        composeRule.onNode(hasText(application.getString(R.string.app_update_notes_expand)) and hasClickAction())
            .performClick()
        composeRule.waitForIdle()

        // 分节标题曾只是一行普通文字，读屏也不会把它当成标题
        composeRule.onNode(hasText("✨ 新功能") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertExists()
        val parent = composeRule.onNodeWithText("应用内更新", substring = true).fetchSemanticsNode()
        val nested = composeRule.onNodeWithText("修复安装确认时的崩溃 #769").fetchSemanticsNode()
        assertTrue(
            "nested item must be indented under its parent: parent=${parent.boundsInRoot} nested=${nested.boundsInRoot}",
            nested.boundsInRoot.left > parent.boundsInRoot.left
        )
        val text = nested.config[SemanticsProperties.Text].single()
        assertEquals(
            listOf("https://github.com/cwuom/NeriPlayer/issues/769"),
            text.getLinkAnnotations(0, text.length).map { (it.item as LinkAnnotation.Url).url }
        )
        assertTrue(
            parent.config[SemanticsProperties.Text].single().spanStyles.any { it.item.fontWeight == FontWeight.SemiBold }
        )
        composeRule.onAllNodesWithText("Commits", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Build UUID", substring = true).assertCountEquals(0)
    }

    @Test
    fun `rendered links open their url through the activity launcher`() {
        render()
        composeRule.onNode(hasText(application.getString(R.string.app_update_notes_expand)) and hasClickAction())
            .performClick()
        composeRule.waitForIdle()

        val node = composeRule.onNodeWithText("修复安装确认时的崩溃 #769").fetchSemanticsNode()
        val text = node.config[SemanticsProperties.Text].single()
        val link = text.getLinkAnnotations(0, text.length).single()
        composeRule.runOnIdle { (link.item as LinkAnnotation.Url).linkInteractionListener?.onClick(link.item) }

        val started = shadowOf(application).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://github.com/cwuom/NeriPlayer/issues/769", started.dataString)
    }

    @Test
    fun `note text maps every inline style onto the annotated string`() {
        val content = AppUpdateNoteText(
            text = "粗体 斜体 删除 code 链接",
            spans = listOf(
                AppUpdateNoteSpan(0, 2, AppUpdateNoteStyle.Bold),
                AppUpdateNoteSpan(3, 5, AppUpdateNoteStyle.Italic),
                AppUpdateNoteSpan(6, 8, AppUpdateNoteStyle.Strikethrough),
                AppUpdateNoteSpan(9, 13, AppUpdateNoteStyle.Code),
                AppUpdateNoteSpan(14, 16, AppUpdateNoteStyle.Link, "https://example.org"),
                // 没有地址的链接区间按普通文字处理
                AppUpdateNoteSpan(0, 1, AppUpdateNoteStyle.Link)
            )
        )
        val styles = AppUpdateNoteTextStyles(SpanStyle(color = Color.Red), TextLinkStyles(SpanStyle(color = Color.Blue)))
        val opened = mutableListOf<String>()

        val annotated: AnnotatedString = content.toAnnotatedString(styles, opened::add)

        assertEquals(
            listOf(0 to 2, 3 to 5, 6 to 8, 9 to 13),
            annotated.spanStyles.map { it.start to it.end }
        )
        assertEquals(styles.code, annotated.spanStyles[3].item)
        val link = annotated.getLinkAnnotations(0, annotated.length).single()
        assertEquals(14 to 16, link.start to link.end)
        (link.item as LinkAnnotation.Url).linkInteractionListener?.onClick(link.item)
        assertEquals(listOf("https://example.org"), opened)
    }

    private fun render() {
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false,
                forceDark = false,
                dynamicColor = false,
                seedColorHex = "6750A4",
                uiStyle = UiStyle.Clean,
                animateColors = false
            ) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AppUpdateReleaseNotes(NOTES)
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        val NOTES = """
            # NeriPlayer 更新日志

            合并 `b8855dfd.12020034` 和 `13a2b4b05.12061521` 两个版本。

            ## ✨ 新功能

            - **应用内更新**（需要手动开启）：支持增量更新包 cwuom/NeriPlayer#766
              - 修复安装确认时的崩溃 #769
            - **歌单**：可从 `txt` / `csv` 导入自定义顺序 #755（@Iceblock0）

            ## 🎵 播放

            - SAF 授权丢失时自动回退，并提示重新授权 #756

            ## Commits
            - 13a2b4b05 perf(download): fetch signed googlevideo ranges in parallel (#873)

            ## Build metadata
            - Build UUID: `92ad677a`
        """.trimIndent()
    }
}
