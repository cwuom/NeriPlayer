package moe.ouom.neriplayer.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 单元测试用的是电脑上的正则，旧系统不支持的写法在这里照样通过，所以直接查源码 */
class OldAndroidRegexTest {
    private val projectRoot = LocalManagementLineBudget.findProjectRoot(File(System.getProperty("user.dir") ?: "."))

    @Test
    fun `main sources avoid script names that Android 9 rejects`() {
        val sources = listOf("app", "modules").flatMap { top ->
            File(projectRoot, top).walkTopDown()
                .onEnter { it.name !in SKIPPED_DIRECTORIES }
                .filter { it.extension in setOf("kt", "java") }
                .filter { "/src/main/" in it.invariantSeparatorsPath }
        }
        assertTrue("没有扫描到主源码", sources.size > MIN_SOURCES)
        val found = sources.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> !line.trimStart().startsWith("*") && !line.trimStart().startsWith("/") && REJECTED in line }
                .map { (index, _) -> "${file.relativeTo(projectRoot).invariantSeparatorsPath}:${index + 1}" }
        }
        assertEquals("Android 9 不认识 $REJECTED…}，改用编码范围", emptyList<String>(), found)
    }

    private companion object {
        const val REJECTED = "\\p{Is"
        const val MIN_SOURCES = 1_000
        val SKIPPED_DIRECTORIES = setOf("build", "test", "androidTest", "cpp", "res", "assets")
    }
}
