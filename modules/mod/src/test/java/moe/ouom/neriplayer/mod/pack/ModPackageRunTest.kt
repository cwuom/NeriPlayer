package moe.ouom.neriplayer.mod.pack

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 由几个文件组成的模组装上以后真的跑起来 */
class ModPackageRunTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private fun pack(entry: String, vararg files: Pair<String, String>) =
        files.fold(ModPackage.ofScript(neri(entry, "permission ui.menu")).asPackage()) { code, (path, text) -> code.with(path, text) }

    /** 菜单项的标题就是脚本算出来的结果 */
    private fun titles(): List<String> = manager.mods.value.single().contributions.menu.map { it.title }

    @Test
    fun filesPicturesAndWordsWorkTogether() = runBlocking {
        harness.install(
            pack(
                """
                import { title } from './lib/title.js'
                neri.menu({ id: 'a', title: title + neri.t('hello', { who: 'x' }) + neri.t('nothing'), onClick: async () => {
                  const picture = await neri.assets.bytes('assets/a.png')
                  console.log([picture.length, (await neri.assets.json('./data/big.json')).ok, neri.assets.list('assets/').join(), neri.assets.has('no.png'), neri.has('packages')].join(' '))
                  await neri.assets.text('missing.txt')
                } })
                """.trimIndent(),
                "lib/title.js" to "import list from '../data/list.json'\nexport const title = list.join('')", "data/list.json" to "[1,2]",
                "data/big.json" to """{"ok":true}""", "assets/a.png" to "12345", "i18n/en.json" to """{"hello":"Hi {who}{other}"}"""
            )
        )
        assertEquals(listOf("12Hi x{other}nothing"), titles())
        val error = assertThrows(ModCallException::class.java) { runBlocking { manager.runMenuItem(ID, "a", harness.services.song) } }
        assertTrue(error.message, "there is no file 'missing.txt'" in error.message.orEmpty())
        assertTrue(harness.log(ID), "5 true assets/a.png false true" in harness.log(ID))
        assertEquals("the entry is read by its place in the package", "mod.js", error.at?.file)
    }

    /** 有些电脑和相机给的扩展名是大写的 */
    @Test
    fun theCaseOfAnExtensionDoesNotMatter() = runBlocking {
        harness.install(
            pack(
                "import { title } from './lib/TITLE.JS'\nneri.menu({ id: 'a', title: title + neri.t('hello'), onClick: () => {} })",
                "lib/TITLE.JS" to "import list from '../data/list.Json'\nexport const title = list.join('')", "data/list.Json" to "[1,2]",
                "i18n/en.JSON" to """{"hello":"Hi"}"""
            )
        )
        assertEquals(listOf("12Hi"), titles())
        val alone = manager.checkSyntax(pack("neri.log('a')", "lib/ALONE.JS" to "const = 1"))
        assertTrue(alone.orEmpty(), "ALONE.JS" in alone.orEmpty())
    }

    @Test
    fun errorsNameTheFileTheyHappenedIn() = runBlocking {
        harness.install(
            pack(
                "import { go } from './lib/deep/go.js'\nneri.menu({ id: 'a', title: 'a', onClick: () => go() })",
                "lib/deep/go.js" to "\n\nexport const go = () => { null.x }"
            )
        )
        val error = assertThrows(ModCallException::class.java) { runBlocking { manager.runMenuItem(ID, "a", harness.services.song) } }
        assertEquals("lib/deep/go.js:3", error.at.toString())
        assertTrue(harness.log(ID), "at lib/deep/go.js:3" in harness.log(ID))
    }

    /** 没有人引用的文件里写错了也会说出来，一次检查就看得到 */
    @Test
    fun theSyntaxOfEveryFileIsChecked() = runBlocking {
        val good = pack("import './a.js'", "a.js" to "export default 1", "unused.js" to "export default 2")
        assertNull(manager.checkSyntax(good))
        assertTrue("unused.js:1" in manager.checkSyntax(good.with("unused.js", "let = = 1")).orEmpty())
        assertTrue("a.js:2" in manager.checkSyntax(good.with("a.js", "\nlet = = 1")).orEmpty())
        assertTrue("Did you mean 'a.js'" in manager.checkSyntax(good.with("mod.js", "import './a'")).orEmpty())
        assertTrue("SyntaxError" in manager.checkSyntax(ModPackage.ofScript("import './a.js'")).orEmpty())
    }

    @Test
    fun scriptAndPackageUpdateEachOther() = runBlocking {
        fun menu(title: String) = "neri.menu({ id: 'a', title: $title, onClick() {} })"
        val script = ModPackage.ofScript(neri(menu("'one'"), "permission ui.menu"))
        assertFalse(harness.install(script).isPackage)
        val pack = pack("import title from './title.js'\n" + menu("title"), "title.js" to "export default 'two'")
        val installed = harness.install(pack)
        assertEquals(listOf("two"), titles())
        assertEquals(listOf("mod.js", "title.js"), installed.files)
        assertEquals(pack.sizes.values.sum(), installed.sizeBytes)
        assertEquals(script.sha256, manager.previousCode(ID)?.sha256)
        assertEquals(pack.sha256, manager.code(ID).sha256)

        val edited = manager.install(manager.inspectEdit(ID, manager.source(ID).replace("title.js'", "title.js' //")), installed.manifest.requestedPermissions)
        assertEquals("the other files stay", listOf("mod.js", "title.js"), edited.files)
        assertEquals("two", titles().single())
        harness.install(script)
        assertEquals(listOf("one"), titles())
        assertEquals(edited.sha256, manager.previousCode(ID)?.sha256)
    }

    /** 重启以后从磁盘上的那一份运行，被换过的不运行 */
    @Test
    fun aPackageStartsFromDiskAndNoticesChanges() = runBlocking {
        val code = pack("import t from './t.js'\nneri.menu({ id: 'a', title: t, onClick: async () => { console.log(await neri.assets.text('a.csv')) } })", "t.js" to "export default 'ok'", "a.csv" to "1,2")
        harness.install(code)
        harness.waitFor("index") { "t.js" in folder.root.resolve("index.json").takeIf { it.exists() }?.readText().orEmpty() }
        val restarted = harness.create()
        restarted.runMenuItem(ID, "a", harness.services.song)
        assertTrue(restarted.logs.of(ID).any { it.message == "1,2" })
        assertEquals("1,2", restarted.file(ID, "a.csv")?.toString(Charsets.UTF_8))

        val changed = ModArchive.write(code.sizes.keys.associateWith { checkNotNull(code.read(it)) } + ("a.csv" to "3,4".toByteArray()), code.index)
        folder.root.resolve("$ID/mod.zip").writeBytes(changed)
        assertThrows(IOException::class.java) { runBlocking { harness.create().file(ID, "a.csv") } }
        Unit
    }
}
