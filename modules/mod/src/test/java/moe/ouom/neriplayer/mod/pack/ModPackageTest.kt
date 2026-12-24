package moe.ouom.neriplayer.mod.pack

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModPackageTest {
    private val entry = "mod.js" to neri("import './lib/a.js'")

    private fun zip(vararg files: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            for ((path, text) in files) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun refused(problem: ManifestProblem, read: () -> Unit): String {
        val error = assertThrows(ManifestException::class.java) { read() }
        assertEquals(problem, error.problem)
        return error.detail.orEmpty()
    }

    @Test
    fun theSameFilesAlwaysGiveTheSameArchive() {
        val code = ModPackage.read(zip("lib/a.js" to "export default 1", entry, "assets/图 标.png" to "png"))
        assertTrue(code.isPackage)
        assertEquals(listOf("assets/图 标.png", "lib/a.js", "mod.js"), code.sizes.keys.toList())
        val again = ModPackage.read(code.toBytes())
        assertEquals(code.sha256, again.sha256)
        assertArrayEquals(code.toBytes(), again.toBytes())
        assertNotEquals(code.sha256, code.with("lib/a.js", "export default 2").sha256)
        assertNotEquals("a path counts too", code.sha256, code.without("lib/a.js").with("lib/b.js", "export default 1").sha256)
        assertEquals(code.sha256, PackIndex.parse(code.index.toString()).sha256)
        // docs/mod/tools/test_pack.py 里是同样的三个文件，打包脚本算出来的指纹要和这里一样
        val shared = ModPackage.of(mapOf("mod.js" to "a", "lib/b.js" to "bb", "assets/封面.png" to "ccc").mapValues { it.value.toByteArray() })
        assertEquals("1a3e3fb5c374c617acb097114dfb02b92e226d20fb8c927cb2ddf308a346eea1", shared.sha256)
    }

    /** 单个脚本的摘要和以前一样，已经装好的模组更新应用以后还能运行 */
    @Test
    fun aSingleScriptStaysWhatItWas() {
        val script = ModPackage.read(entry.second.toByteArray())
        assertFalse(script.isPackage)
        assertEquals(ModManifestParser.sha256Hex(entry.second), script.sha256)
        assertEquals(entry.second, script.toBytes().toString(Charsets.UTF_8))
        assertNull(script.importable())
        assertTrue("another file turns it into a package", script.with("lib/a.js", "").isPackage)
        assertFalse(script.with("mod.js", "x").isPackage)
        assertTrue(script.asPackage().isPackage)
    }

    @Test
    fun aFolderAroundEverythingIsTakenOff() {
        val code = ModPackage.read(
            zip("repo-main/mod.js" to entry.second, "repo-main/lib/a.js" to "", "repo-main/.git/config" to "x", "repo-main/LICENSE" to "MIT", "repo-main/neri-mod.d.ts" to "x", "repo-main/tool.exe" to "x")
        )
        assertEquals(setOf("mod.js", "lib/a.js"), code.sizes.keys)
        assertEquals(listOf("LICENSE", "tool.exe"), code.skipped)
        refused(ManifestProblem.MissingEntry) { ModPackage.read(zip("a/mod.js" to entry.second, "b/x.js" to "")) }
        refused(ManifestProblem.MissingEntry) { ModPackage.read(zip("index.js" to entry.second)) }
    }

    @Test
    fun strangePathsAreRefused() {
        for (path in listOf("../x.js", "a/../../x.json", "/etc/x.txt", "a//b.png", "a/b /x.json", "a/b./x.json", "a:b.png", "中文.js", "a b.js", "x".repeat(170) + ".js", "a/b/c/d/e/f/g/h/i.js")) {
            assertTrue(path, path.take(20).trim('/') in refused(ManifestProblem.InvalidPath) { ModPackage.read(zip(entry, path to "x")) })
        }
        refused(ManifestProblem.InvalidPath) { ModPackage.read(zip(entry, "..\\..\\x.js" to "x")) }
        refused(ManifestProblem.InvalidPath) { ModPackage.read(zip(entry, "lib/A.js" to "", "lib/a.js" to "")) }
        refused(ManifestProblem.InvalidPath) { ModPackage.read(zip(entry, "a.txt" to "", "a.txt/b.txt" to "")) }
        refused(ManifestProblem.InvalidPath) { ModPackage.ofScript("x").with("tool.exe", "x") }
        for (path in listOf("mod.js", "lib/api-2.min.js", "assets/封面 图.png", "i18n/zh-Hant.json")) assertNull(path, PackPaths.problemOf(path))
    }

    @Test
    fun hugeArchivesStopEarly() {
        val large = "a".repeat(ModPackage.MAX_FILE_BYTES + 1)
        assertTrue("it is small while it is packed", zip(entry, "a.txt" to large).size < 100_000)
        refused(ManifestProblem.PackageTooLarge) { ModPackage.read(zip(entry, "a.txt" to large)) }
        refused(ManifestProblem.PackageTooLarge) { ModPackage.read(zip(entry, "a.exe" to large)) }
        val half = large.dropLast(2)
        refused(ManifestProblem.PackageTooLarge) { ModPackage.read(zip(entry, "a.txt" to half, "b.txt" to half, "c.txt" to half)) }
        refused(ManifestProblem.PackageTooLarge) { ModPackage.read(zip(entry, *Array(ModPackage.MAX_FILES) { "f/$it.txt" to "" })) }
        refused(ManifestProblem.PackageTooLarge) { ModPackage.read(zip(entry, *Array(5_000) { "f/$it.exe" to "" })) }
        refused(ManifestProblem.TooLarge) { ModPackage.read(zip(entry, "a.js" to "a".repeat(ModManifestParser.MAX_SCRIPT_CHARS * 3))) }
    }

    /** 不看的文件和文件夹不进内存，但是要解开才跳得过去，塞得太多一样不收 */
    @Test
    fun whatIsIgnoredCannotHoldUpAnInstallation() {
        val piece = "a".repeat(ModPackage.MAX_FILE_BYTES)
        assertEquals("a repository with its history still installs", 1, ModPackage.read(zip(entry, ".git/pack" to piece, "node_modules/x.js" to piece)).sizes.size)
        val hidden = Array(9) { ".git/$it" to piece }
        assertTrue("it is small while it is packed", zip(entry, *hidden).size < 1_000_000)
        refused(ManifestProblem.PackageTooLarge) { ModPackage.read(zip(entry, *hidden)) }
        refused(ManifestProblem.PackageTooLarge) { ModPackage.read(zip(entry, *Array(9) { "folder$it/" to piece })) }
    }

    @Test
    fun brokenArchivesAreRefused() {
        val whole = ModPackage.read(zip(entry, "a.txt" to "text ".repeat(500))).toBytes()
        refused(ManifestProblem.InvalidArchive) { ModPackage.read(whole.copyOf(whole.size / 2)) }
        refused(ManifestProblem.InvalidArchive) { ModPackage.read(whole.also { it[60] = (it[60] + 1).toByte() }) }
    }

    /** 交给引擎的只有代码和不大的文字，图片和大块的数据用到时才读 */
    @Test
    fun onlyCodeAndSmallTextsAreLoadedAtTheStart() {
        val code = ModPackage.read(
            zip(entry, "lib/a.js" to "1", "data/small.json" to "{}", "data/large.json" to " ".repeat(300 * 1024), "assets/a.png" to "x", "i18n/zh.json" to "{}", "looks/snow.agsl" to "half4")
        )
        assertEquals(setOf("lib/a.js", "data/small.json", "looks/snow.agsl"), code.importable()?.keys)
    }

    @Test
    fun wordsFollowTheLanguageAndFillGapsFromOthers() {
        val code = ModPackage.read(
            zip(
                entry, "i18n/en.json" to """{"name":"Sea","login":{"title":"Sign in","hint":"Hint"}}""", "i18n/zh.json" to """{"name":"海","login":{"title":"登录"}}""",
                "i18n/ja.json" to """{"name":"うみ","only":"日本"}"""
            )
        )
        val chinese = ModWords.read(code, "zh-CN")
        assertEquals("海 登录 Hint 日本", listOf("name", "login.title", "login.hint", "only").joinToString(" ") { chinese.getValue(it) })
        assertEquals("Sea", ModWords.read(code, "fr").getValue("name"))
        assertEquals(emptyMap<String, String>(), ModWords.read(ModPackage.ofScript("x"), "zh"))
        assertTrue("i18n/zh.json" in refused(ManifestProblem.InvalidWords) { ModWords.read(code.with("i18n/zh.json", "{ nope"), "zh") })
        assertTrue("a.b" in refused(ManifestProblem.InvalidWords) { ModWords.read(code.with("i18n/zh.json", """{"a":{"b":[1]}}"""), "zh") })
    }

    @Test
    fun theManifestTakesItsWordsFromThePackage() {
        val script = neri("", """setting {"key":"q","type":"select","title":"%quality%","options":[{"value":"%x","title":"%high%"}],"default":"%x"}""")
            .replace("@name Test", "@name %name%\n * @description %missing%")
        val manifest = ModManifestParser.parse(script, "zh", words = mapOf("name" to "海", "quality" to "音质", "high" to "高"))
        assertEquals(listOf("海", "%missing%", "音质"), listOf(manifest.name, manifest.description, manifest.settings.single().title))
        assertEquals("高", manifest.settings.single().options.single().title)
        assertEquals(JsonPrimitive("%x"), manifest.settings.single().default)
    }
}
