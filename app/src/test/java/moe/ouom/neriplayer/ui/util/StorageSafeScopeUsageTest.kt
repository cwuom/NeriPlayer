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
        val inner = "Dialog {\nval scope = rememberStorageSafeScope()\n}\n"
        assertEquals(
            listOf("settingsRepository.setTheme("),
            unsafeWrites("val scope = rememberCoroutineScope()\n$inner$write")
        )
        val handedToClass = "fun remember() {\nval scope = rememberCoroutineScope()\n}\nclass Actions(val scope: CoroutineScope) {\n"
        assertEquals(listOf("settingsRepository.setTheme("), unsafeWrites("$handedToClass$write"))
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
            "runCatching { repo.setTheme(1) }.onFailure { if (it is CancellationException) throw it; log(it) }",
            "try { repo.setTheme(1) } catch (_: Exception) { log() }",
            "try { repo.setTheme(1) } catch (e: CancellationException) { throw e } catch (e: Exception) { log(e) }",
            "try { settingsRepository.setTheme(1) } catch (e: IOException) { log(e) }",
            "fun save(repo: SettingsRepository) = try { repo.setTheme(1) } catch (e: IOException) { log(e) }"
        )
        val passedOn = listOf(
            "try { refresh() } catch (_: Exception) {}; repo.setTheme(1)",
            "try { repo.setTheme(1) } finally { close() }",
            "try { repo.setTheme(1) } catch (e: Exception) { throw e }",
            "try { repo.setTheme(1) } catch (e: IOException) { log(e) }",
            "try { repo.setTheme(1) } catch (e: IllegalStateException) { log(e) }",
            "runCatching { repo.setTheme(1) }.getOrThrow()",
            "runCatching { repo.setTheme(1) }\n    .getOrThrow()",
            "runCatching { repo.setTheme(1) }.onFailure { log(it) }.getOrThrow()",
            "runCatching { repo.setTheme(1) }.onFailure { throw it }",
            "runCatching { repo.setTheme(1) }.onSuccess { log() }.getOrElse { throw it }"
        )
        fun check(code: String) = unsafeWrites("val scope = rememberCoroutineScope()\nscope.launch { $code }")
        for (code in endsHere) assertEquals(code, emptyList<String>(), check(code))
        for (code in passedOn) assertEquals(code, listOf("repo.setTheme("), check(code))
    }

    private fun unsafeWrites(source: String): List<String> {
        val launched = launch.findAll(source)
            .filter { isUnsafe(source, it.groupValues[1], before = it.range.first) }
            .mapNotNull { storageWrite.find(withoutHandledBlocks(blockFrom(source, it.range.last), source))?.value }
        // 连同设置仓库一起交给别处的作用域，写入发生在另一个文件里
        val handedOver = callWithStorage.findAll(source)
            .filter { isUnsafe(source, it.groupValues[1], before = it.range.first) }
            .map { it.value }
        return (launched + handedOver).toList()
    }

    /** 看离它最近、还没出范围的同名作用域是怎么来的；都出了范围时多半是传进来的，看最近创建的那个 */
    private fun isUnsafe(source: String, scope: String, before: Int): Boolean {
        val declared = scopeDeclaration.findAll(source.take(before)).filter { it.groupValues[1] == scope }.toList()
        val nearest = declared.lastOrNull { staysOpen(source, it.range.last + 1, before) } ?: declared.lastOrNull()
        return nearest?.groupValues?.get(2) == "rememberCoroutineScope"
    }

    private fun staysOpen(source: String, from: Int, to: Int): Boolean {
        var depth = 0
        return (from until to).none { index ->
            if (source[index] == '{') depth++
            source[index] == '}' && --depth < 0
        }
    }

    private fun withoutHandledBlocks(body: String, source: String): String {
        val start = handled.find(body) ?: return body
        val block = blockFrom(body, start.range.last)
        val after = body.afterBlock(start.range.last, block)
        val swallowed = if (start.groupValues[1] == "try") catchesStorageFailure(after, failuresOf(block, source)) else !rethrows(after)
        return body.take(start.range.first) + withoutHandledBlocks((if (swallowed) "" else block) + after, source)
    }

    /** 写设置只会抛 IOException，写数据库抛的是 SQLiteException，看不出写哪里时按数据库算 */
    private fun failuresOf(block: String, source: String): Set<String> {
        val onlySettings = storageWrite.findAll(block).map { it.value.substringBefore('.') }.all { target ->
            "ettings" in target || Regex("""\b$target: SettingsRepository\b""").containsMatchIn(source)
        }
        return if (onlySettings) anyFailure + "IOException" else anyFailure
    }

    /** 第一个接得住写入失败的 catch 说了算，它里面再抛出去就等于没处理 */
    private tailrec fun catchesStorageFailure(after: String, failures: Set<String>): Boolean {
        val clause = catchClause.find(after) ?: return false
        val block = blockFrom(after, clause.range.last)
        if (clause.groupValues[1] in failures) return !throws.containsMatchIn(block)
        return catchesStorageFailure(after.afterBlock(clause.range.last, block), failures)
    }

    /** runCatching 后面一串调用里有 getOrThrow，或者哪个回调又抛了出去，失败就没有停在这里 */
    private tailrec fun rethrows(after: String): Boolean {
        val call = chainedCall.find(after) ?: return false
        val open = call.range.last
        val block = if (after[open] == '{') blockFrom(after, open) else null
        if (call.groupValues[1] == "getOrThrow" || throws.containsMatchIn(call.value + block.orEmpty())) return true
        return rethrows(if (block != null) after.afterBlock(open, block) else after.drop(open + 1))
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
        val anyFailure = setOf("Exception", "Throwable")

        /** 取消不是写入失败，照常往外抛 */
        val throws = Regex("""(?<!is CancellationException\) )\bthrow\b""")
        val chainedCall = Regex("""^\s*\.(\w+)(?:\([^()]*\))?(?: *\{)?""")
        val callWithStorage = Regex("""\b\w+\((?=[^()]*\b\w*(?:[rR]epo(?:sitory)?|[pP]references)\b(?!\.))[^()]*\b(\w*[sS]cope)\b[^()]*\)""")
        val storageWrite = Regex(
            """\b\w*([rR]epo|[rR]epository|[sS]ettings|[sS]tore)\.""" +
                """(set|save|add|remove|delete|update|clear|create|rename|move|toggle|insert|reset|replace|restore)\w*\("""
        )
    }
}
