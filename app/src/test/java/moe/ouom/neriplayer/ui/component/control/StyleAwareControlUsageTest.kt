package moe.ouom.neriplayer.ui.component.control

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 两种界面风格各画各的控件，靠的是所有页面都从 control 包取控件。
 * 直接引用 Material 的同名控件会让简洁风格里又冒出 Material 的样子，编译器不会提醒，由这里拦住。
 */
class StyleAwareControlUsageTest {

    private val sourceRoot = File("src/main/java").also {
        assertTrue("source root not found from ${File(".").absolutePath}", it.isDirectory)
    }

    private val sources = sourceRoot.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .associate { it.relativeTo(sourceRoot).invariantSeparatorsPath to it.readText() }
        .filterKeys { "/ui/component/control/" !in it }

    @Test
    fun `screens take their controls from the style-aware package`() {
        val offenders = sources.filterKeys { it !in stockControlFiles }.flatMap { (path, text) ->
            controls.filter { name -> text.takesStock(name) }.map { "$path: $it" }
        }
        assertEquals("Material controls used directly", emptyList<String>(), offenders)
    }

    @Test
    fun `material tabs and segmented buttons are only drawn after checking the style`() {
        val offenders = sources.filterValues { text ->
            materialOnly.containsMatchIn(text) && "NeriDesign.isClean" !in text
        }.keys
        assertEquals("Material-only widgets without a clean counterpart", emptySet<String>(), offenders)
    }

    /** 弹窗说明自己会滚动，横屏弹窗的按钮区也会滚动，两层套在一起一打开就崩 */
    @Test
    fun `a button label is never the scrolling dialog text`() {
        assertEquals(emptySet<String>(), sources.filterValues(scrollingLabel::containsMatchIn).keys)
    }

    /** 先看得出违规的写法，上面几条“没有违规”才算数 */
    @Test
    fun `the checks recognize a stock control however it is written`() {
        listOf(
            "import androidx.compose.material3.Switch\n",
            "import androidx.compose.material3.Switch as StockSwitch\n",
            "import androidx.compose.material3.*\nSwitch(checked = true)",
            "androidx.compose.material3.Switch(checked = true)"
        ).forEach { assertTrue(it, it.takesStock("Switch")) }
        assertTrue("import androidx.compose.material3.pulltorefresh.PullToRefreshBox".takesStock("PullToRefreshBox"))
        listOf(
            "import moe.ouom.neriplayer.ui.component.control.Switch\nSwitch(checked = true)",
            "import androidx.compose.material3.*\nimport moe.ouom.neriplayer.ui.component.control.Switch\nSwitch(checked = true)",
            "import androidx.compose.material3.*\nHapticSwitch(checked = true)"
        ).forEach { assertFalse(it, it.takesStock("Switch")) }

        assertTrue(materialOnly.containsMatchIn("import androidx.compose.material3.SegmentedButton"))
        assertTrue(scrollingLabel.containsMatchIn("TextButton(onClick = close, text = { DialogMessage(message) })"))
        assertFalse(
            scrollingLabel.containsMatchIn("TextButton(onClick = close) { Text(ok) }\nAlertDialog(text = { DialogMessage(message) })")
        )
    }

    @Test
    fun `every name guarded here still exists in the control package`() {
        val declared = File(sourceRoot, "moe/ouom/neriplayer/ui/component/control").walkTopDown()
            .filter { it.isFile }.joinToString("\n") { it.readText() }
        val missing = controls.filterNot { Regex("^internal fun $it\\(", RegexOption.MULTILINE).containsMatchIn(declared) }
        assertEquals(emptyList<String>(), missing)
    }

    private fun String.takesStock(name: String): Boolean {
        if (Regex("^import androidx\\.compose\\.material3\\.(pulltorefresh\\.)?$name( as \\w+)?$", RegexOption.MULTILINE).containsMatchIn(this)) return true
        if (Regex("androidx\\.compose\\.material3\\.$name\\(").containsMatchIn(this)) return true
        // 通配导入时必须再显式导入 control 包里的同名控件，否则取到的仍是 Material 的
        return "import androidx.compose.material3.*" in this &&
            "import moe.ouom.neriplayer.ui.component.control.$name" !in this &&
            "import moe.ouom.neriplayer.ui.component.control.*" !in this &&
            Regex("(?<![\\w.])$name\\(").containsMatchIn(this)
    }

    private companion object {
        val controls = listOf(
            "Button", "FilledTonalButton", "OutlinedButton", "TextButton", "FloatingActionButton",
            "IconButton", "FilledIconButton", "FilledTonalIconButton",
            "Checkbox", "TriStateCheckbox", "RadioButton", "Switch", "Slider",
            "FilterChip", "AssistChip", "OutlinedTextField",
            "CircularProgressIndicator", "LinearProgressIndicator", "PullToRefreshBox", "ElevatedCard"
        )

        val materialOnly = Regex(
            "^import androidx\\.compose\\.material3\\.(SegmentedButton|PrimaryTabRow|PrimaryScrollableTabRow|ripple)$",
            RegexOption.MULTILINE
        )

        val scrollingLabel = Regex("Button\\((?:(?!Button\\(|Dialog\\()[\\s\\S])*?\\btext = \\{ DialogMessage\\(")

        /** 颜色全部自己指定、两种风格共用同一外观的地方。 */
        val stockControlFiles = setOf(
            // 封面上的玻璃搜索框，两种风格都是白字白光标
            "moe/ouom/neriplayer/ui/screen/playlist/LocalPlaylistDetailModernComponentsSearch.kt",
            // 透明的 ElevatedCard 只当作圆角裁剪容器，底色由玻璃层画
            "moe/ouom/neriplayer/ui/screen/tab/settings/page/MiuixSettingsScaffold.kt"
        )
    }
}
