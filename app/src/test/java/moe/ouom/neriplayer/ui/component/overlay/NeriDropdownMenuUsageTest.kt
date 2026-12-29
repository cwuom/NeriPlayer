package moe.ouom.neriplayer.ui.component.overlay

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeriDropdownMenuUsageTest {

    @Test
    fun `screens use the style-aware dropdown instead of the material one`() {
        val sourceRoot = File("src/main/java")
        assertTrue("source root not found from ${File(".").absolutePath}", sourceRoot.isDirectory)
        // 直接用 Material 菜单会绕过 Clean 的毛玻璃菜单, 只允许封装它的 overlay 包引用
        val offenders = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filterNot { it.invariantSeparatorsPath.contains("/ui/component/overlay/") }
            .filter { usesMaterialMenu(it.readText()) }
            .map { it.relativeTo(sourceRoot).invariantSeparatorsPath }
            .toList()
        assertTrue("Material DropdownMenu used directly in: $offenders", offenders.isEmpty())
    }

    @Test
    fun `the check recognizes the material menu however it is written`() {
        listOf(
            "import androidx.compose.material3.DropdownMenu\n",
            "import androidx.compose.material3.DropdownMenuItem as Item\n",
            "androidx.compose.material3.DropdownMenu(expanded = open)",
            "import androidx.compose.material3.*\nDropdownMenu(expanded = open)",
            "import androidx.compose.material3.*\nimport $OVERLAY.DropdownMenuItem\nDropdownMenu(expanded = open)"
        ).forEach { assertTrue(it, usesMaterialMenu(it)) }
        listOf(
            "import $OVERLAY.DropdownMenu\nDropdownMenu(expanded = open)",
            "import androidx.compose.material3.*\nimport $OVERLAY.DropdownMenu\nDropdownMenu(expanded = open)",
            "import androidx.compose.material3.*\nText(title)"
        ).forEach { assertFalse(it, usesMaterialMenu(it)) }
    }

    private fun usesMaterialMenu(source: String): Boolean {
        if (Regex("androidx\\.compose\\.material3\\.DropdownMenu(Item)?\\b").containsMatchIn(source)) return true
        // 通配导入时必须再显式导入 overlay 包里的同名菜单, 否则取到的仍是 Material 的
        return "import androidx.compose.material3.*" in source && listOf("DropdownMenu", "DropdownMenuItem").any { name ->
            Regex("(?<![\\w.])$name\\(").containsMatchIn(source) &&
                !Regex("^import $OVERLAY\\.$name$", RegexOption.MULTILINE).containsMatchIn(source)
        }
    }

    private companion object {
        const val OVERLAY = "moe.ouom.neriplayer.ui.component.overlay"
    }
}
