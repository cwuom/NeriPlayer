package moe.ouom.neriplayer.ui.util

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 存储写满时写设置必然失败，普通的界面协程一失败就会带走整个应用。
 * 界面里写设置或数据库要用 [rememberStorageSafeScope]，或者自己接住失败；编译器不会提醒，由这里拦住。
 */
class StorageSafeScopeUsageTest {
    @Test
    fun `screens do not write storage from a scope that ends the app on failure`() {
        val root = File("src/main/java")
        assertTrue("source root not found from ${File(".").absolutePath}", root.isDirectory)
        val offenders = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            unsafeWrites(file.readText()).map { "${file.relativeTo(root).invariantSeparatorsPath}: $it" }
        }.toList()
        assertEquals("Use rememberStorageSafeScope() here", emptyList<String>(), offenders)
    }

    @Test
    fun `the check tells safe and unsafe writes apart`() {
        val write = "scope.launch { withContext(io) { settingsRepository.setTheme(1) } }"
        assertEquals(listOf("settingsRepository.setTheme("), unsafeWrites("val scope = rememberCoroutineScope()\n$write"))
        assertEquals(emptyList<String>(), unsafeWrites("val scope = rememberStorageSafeScope()\n$write"))
        assertEquals(
            emptyList<String>(),
            unsafeWrites("val scope = rememberCoroutineScope()\n}\nval scope = rememberStorageSafeScope()\n$write")
        )
        assertEquals(
            listOf("rememberActions(repo, scope)"),
            unsafeWrites("val scope = rememberCoroutineScope()\nval actions = rememberActions(repo, scope)")
        )
        assertEquals(
            emptyList<String>(),
            unsafeWrites("val scope = rememberStorageSafeScope()\nval actions = rememberActions(repo, scope)")
        )
    }

    @Test
    fun `only a failure that really ends here counts as handled`() {
        val endsHere = listOf(
            "runCatching { repo.setTheme(1) }",
            "runCatching { repo.setTheme(1) }.onFailure { log(it) }",
            "try { repo.setTheme(1) } catch (_: Exception) { log() }",
            "try { repo.setTheme(1) } catch (e: CancellationException) { throw e } catch (e: IOException) { log(e) }"
        )
        val passedOn = listOf(
            "try { refresh() } catch (_: Exception) {}; repo.setTheme(1)",
            "try { repo.setTheme(1) } finally { close() }",
            "try { repo.setTheme(1) } catch (e: IOException) { throw e }",
            "try { repo.setTheme(1) } catch (e: IllegalStateException) { log(e) }",
            "runCatching { repo.setTheme(1) }.getOrThrow()",
            "runCatching { repo.setTheme(1) }\n    .getOrThrow()",
            "runCatching { repo.setTheme(1) }.onFailure { log(it) }.getOrThrow()"
        )
        fun check(code: String) = unsafeWrites("val scope = rememberCoroutineScope()\nscope.launch { $code }")
        for (code in endsHere) assertEquals(code, emptyList<String>(), check(code))
        for (code in passedOn) assertEquals(code, listOf("repo.setTheme("), check(code))
    }

    private fun unsafeWrites(source: String): List<String> {
        val launched = launch.findAll(source)
            .filter { isUnsafe(source, it.groupValues[1], before = it.range.first) }
            .mapNotNull { storageWrite.find(withoutHandledBlocks(blockFrom(source, it.range.last)))?.value }
        // 连同设置仓库一起交给别处的作用域，写入发生在另一个文件里
        val handedOver = callWithStorage.findAll(source)
            .filter { isUnsafe(source, it.groupValues[1], before = it.range.first) }
            .map { it.value }
        return (launched + handedOver).toList()
    }

    /** 看离它最近的那个同名作用域是怎么来的 */
    private fun isUnsafe(source: String, scope: String, before: Int) = scopeDeclaration.findAll(source.take(before))
        .lastOrNull { it.groupValues[1] == scope }?.groupValues?.get(2) == "rememberCoroutineScope"

    private fun withoutHandledBlocks(body: String): String {
        val start = handled.find(body) ?: return body
        val block = blockFrom(body, start.range.last)
        val after = body.afterBlock(start.range.last, block)
        val swallowed = if (start.groupValues[1] == "try") catchesStorageFailure(after) else !rethrows(after)
        return body.take(start.range.first) + withoutHandledBlocks((if (swallowed) "" else block) + after)
    }

    /** 第一个接得住写入失败的 catch 说了算，它里面再抛出去就等于没处理 */
    private tailrec fun catchesStorageFailure(after: String): Boolean {
        val clause = catchClause.find(after) ?: return false
        val block = blockFrom(after, clause.range.last)
        if (clause.groupValues[1] in storageFailures) return !throws.containsMatchIn(block)
        return catchesStorageFailure(after.afterBlock(clause.range.last, block))
    }

    /** runCatching 后面一串调用里有 getOrThrow 的，失败还是会抛出去 */
    private tailrec fun rethrows(after: String): Boolean {
        val call = chainedCall.find(after) ?: return false
        if (call.groupValues[1] == "getOrThrow") return true
        val open = call.range.last
        return rethrows(if (after[open] == '{') after.afterBlock(open, blockFrom(after, open)) else after.drop(open + 1))
    }

    private fun String.afterBlock(openBrace: Int, block: String) = drop(openBrace + block.length + 2)

    private fun blockFrom(source: String, openBrace: Int): String {
        var depth = 0
        for (index in openBrace until source.length) {
            if (source[index] == '{') depth++
            if (source[index] == '}' && --depth == 0) return source.substring(openBrace + 1, index)
        }
        return source.substring(openBrace + 1)
    }

    private companion object {
        val scopeDeclaration = Regex("""val (\w+)(?:: CoroutineScope)? = (rememberCoroutineScope|rememberStorageSafeScope)\(\)""")
        val launch = Regex("""\b(\w+)\.launch(?:\([^)]*\))? \{""")
        val handled = Regex("""\b(runCatching|try|saveSafely) *(?:\([^)]*\) *)?\{""")
        val catchClause = Regex("""^\s*catch *\(\w+: *(\w+)\) *\{""")
        val storageFailures = setOf("Exception", "Throwable", "IOException")
        val throws = Regex("""\bthrow\b""")
        val chainedCall = Regex("""^\s*\.(\w+)(?:\([^()]*\))?(?: *\{)?""")
        val callWithStorage = Regex("""\b\w+\((?=[^()]*\b\w*(?:[rR]epo(?:sitory)?|[pP]references)\b(?!\.))[^()]*\b(\w*[sS]cope)\b[^()]*\)""")
        val storageWrite = Regex(
            """\b\w*([rR]epo|[rR]epository|[sS]ettings|[sS]tore)\.""" +
                """(set|save|add|remove|delete|update|clear|create|rename|move|toggle|insert|reset|replace|restore)\w*\("""
        )
    }
}
