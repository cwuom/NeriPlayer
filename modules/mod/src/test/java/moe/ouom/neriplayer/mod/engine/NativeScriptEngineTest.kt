package moe.ouom.neriplayer.mod.engine

import moe.ouom.neriplayer.mod.HostEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NativeScriptEngineTest {
    /** 模组里的其他文件 */
    private val files = HashMap<String, String>()
    private val host = object : ScriptHost {
        override fun call(method: String, payload: String?): String? = when (method) {
            "module" -> files[payload] ?: throw IllegalArgumentException("no file '$payload'")
            "fail" -> throw IllegalStateException("host 😀 %s")
            else -> payload
        }

        override fun transform(
            operation: String, text: String?, first: ByteArray?, second: ByteArray?, third: ByteArray?
        ): ByteArray? = if (operation == "none") null else first?.reversedArray()
    }

    @Before
    fun setUp() = HostEngine.require()

    private fun <T> engine(limits: ScriptLimits = ScriptLimits(), use: (NativeScriptEngine) -> T): T =
        NativeScriptEngine(host, limits).use(use)

    private fun NativeScriptEngine.handler(body: String) =
        evaluate("{ const host = __neri_host, bytes = __neri_bytes; __neri_dispatcher((type, payload) => { $body }) }", "t.js", 2_000)

    @Test
    fun textSurvivesTheRoundTrip() = engine {
        it.handler("return host('echo', payload)")
        for (text in listOf("", "中文", "😀 emoji", "\u0000 nul", "\uD800 lone surrogate")) {
            assertEquals(text, it.dispatch("x", text, 1_000))
        }
        assertEquals(null, it.dispatch("x", null, 1_000))
    }

    @Test
    fun binaryDataSurvivesTheRoundTrip() = engine {
        it.handler("return Array.from(bytes('reverse', null, new Uint8Array([1, 2, 255]))).join()")
        assertEquals("255,2,1", it.dispatch("x", null, 1_000))
        it.handler("return String(bytes('none', null))")
        assertEquals("null", it.dispatch("x", null, 1_000))
    }

    @Test
    fun hostExceptionBecomesACatchableError() = engine {
        it.handler("try { host('fail') } catch (error) { return error.message }")
        assertTrue(checkNotNull(it.dispatch("x", null, 1_000)).startsWith("host "))
    }

    @Test
    fun runawayCodeIsInterruptedAndEngineStaysUsable() = engine {
        it.handler("if (payload === 'loop') { try { for (;;) {} } catch { return 'escaped' } } return 'ok'")
        val error = assertThrows(ScriptException::class.java) { it.dispatch("x", "loop", 100) }
        assertEquals(ScriptFailure.Interrupted, error.failure)
        assertEquals("ok", it.dispatch("x", "", 1_000))
    }

    @Test
    fun endlessMicrotasksAreInterrupted() = engine {
        it.handler("const again = () => { Promise.resolve().then(again) }; again()")
        val error = assertThrows(ScriptException::class.java) { it.dispatch("x", null, 100) }
        assertEquals(ScriptFailure.Interrupted, error.failure)
    }

    @Test
    fun hostileErrorDescriptionCannotHang() = engine {
        it.handler("throw { toString() { for (;;) {} } }")
        val error = assertThrows(ScriptException::class.java) { it.dispatch("x", null, 100) }
        assertEquals(ScriptFailure.Interrupted, error.failure)
    }

    /** 没人接住的错误要等这一轮结束才描述，那时超时也要算在这个脚本头上 */
    @Test
    fun hostileRejectionIsReportedAsATimeout() = engine {
        it.handler("Promise.reject({ toString() { for (;;) {} } }); return 'fine'")
        val error = assertThrows(ScriptException::class.java) { it.dispatch("x", null, 100) }
        assertEquals(ScriptFailure.Interrupted, error.failure)
    }

    @Test
    fun memoryLimitHoldsPerEngine() {
        engine(ScriptLimits(memoryBytes = 4L * 1024 * 1024)) {
            it.handler("const all = []; for (;;) all.push(new Array(1000).fill(1))")
            val error = assertThrows(ScriptException::class.java) { it.dispatch("x", null, 5_000) }
            assertEquals(ScriptFailure.OutOfMemory, error.failure)
            it.handler("return 'recovered'")
            assertEquals("recovered", it.dispatch("x", null, 1_000))
        }
    }

    @Test
    fun cancelFromAnotherThreadStopsTheScript() = engine {
        it.handler("for (;;) {}")
        Thread { Thread.sleep(50); it.cancel() }.start()
        val started = System.nanoTime()
        assertThrows(ScriptException::class.java) { it.dispatch("x", null, 30_000) }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    @Test
    fun closedEngineRejectsUseInsteadOfCrashing() {
        val engine = NativeScriptEngine(host)
        engine.close()
        engine.close()
        engine.cancel()
        assertThrows(IllegalStateException::class.java) { engine.dispatch("x", null, 100) }
    }

    /** 每个文件只执行一次，路径从引用它的那个文件算起 */
    @Test
    fun filesImportEachOther() = engine {
        files += mapOf(
            "lib/a.js" to "import { twice } from './math/twice.js'; import data from '../data/list.json'; globalThis.loads = (globalThis.loads ?? 0) + 1; export const sum = twice(data[1])",
            "lib/math/twice.js" to "import { base } from '/lib/base.js'; export const twice = (n) => n * 2 + base",
            "lib/base.js" to "import '../lib/a.js'; export const base = 1",
            "data/list.json" to "[1, 20]", "words.txt" to "你好 😀"
        )
        it.evaluate(
            "import { sum } from './lib/a.js'; import './lib/base.js'; import words from './words.txt'\n" +
                "__neri_dispatcher(() => [sum, words, globalThis.loads].join())",
            "mod.js", 2_000, isModule = true
        )
        assertEquals("41,你好 😀,1", it.dispatch("x", null, 1_000))
    }

    @Test
    fun importsStayInsideTheModAndSayWhatIsWrong() {
        fun failure(source: String, checkOnly: Boolean = true): String = engine {
            assertThrows(ScriptException::class.java) {
                if (checkOnly) it.check(source, "lib/deep/x.js", 2_000, isModule = true) else it.evaluate(source, "lib/deep/x.js", 2_000, isModule = true)
            }.message.orEmpty()
        }
        files += mapOf("lib/broken.js" to "export const a = 1\nexport const b = = 2", "bad.json" to "{ nope }", "throws.js" to "\n\nthrow new Error('at start')", "words.js" to "")
        assertTrue(failure("import '../../../etc/passwd'"), "outside of this mod" in failure("import '../../../etc/passwd'"))
        assertTrue("only files of this mod" in failure("import 'https://example.com/x.js'"))
        assertTrue("write it as './lodash'" in failure("import 'lodash'"))
        assertTrue("no file 'lib/deep/y.js'" in failure("import './y.js'"))
        assertTrue(failure("import '../broken.js'"), "lib/broken.js:2" in failure("import '../broken.js'"))
        assertTrue(failure("import '/bad.json'"), "bad.json" in failure("import '/bad.json'"))
        assertTrue("missing" in failure("import { missing } from '/words.js'", checkOnly = false))
        assertTrue(failure("import '/throws.js'", checkOnly = false), "throws.js:3" in failure("import '/throws.js'", checkOnly = false))
        assertTrue("waiting for something" in failure("await new Promise(() => {})", checkOnly = false))
    }

    /** 没有等待任何东西的顶层 await 在这一轮就能做完 */
    @Test
    fun aSettledAwaitAtTheTopIsFine() = engine {
        it.evaluate("const value = await Promise.resolve('ready'); __neri_dispatcher(() => value)", "mod.js", 2_000, isModule = true)
        assertEquals("ready", it.dispatch("x", null, 1_000))
    }

    @Test
    fun enginesDoNotShareGlobals() = engine { first ->
        engine { second ->
            first.evaluate("globalThis.secret = 1", "a.js", 1_000)
            second.handler("return typeof secret")
            assertEquals("undefined", second.dispatch("x", null, 1_000))
        }
        assertArrayEquals(byteArrayOf(2, 1), host.transform("x", null, byteArrayOf(1, 2), null, null))
    }
}
