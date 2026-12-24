package moe.ouom.neriplayer.mod.workshop

import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.manifest.ModPermission
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** AI 工具写由几个文件组成的模组 */
class WorkshopPackageTest {
    @get:Rule
    val folder = TemporaryFolder()
    private lateinit var harness: ModTestHarness
    private lateinit var workshop: ModWorkshop
    private lateinit var tools: WorkshopTools
    private val manager get() = harness.manager

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        val declarations = File(System.getProperty("neri.mod.docs"), "neri-mod.d.ts")
        val authoring = ModAuthoring({ if (it == declarations.name) declarations.readText() else HostEngine.runtimeScript(it) }, { "en" })
        workshop = ModWorkshop(manager, authoring, ModTrials(manager, WorkshopToolsTest.FakeStage()), 0L)
        tools = WorkshopTools(workshop)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun call(name: String, vararg values: Pair<String, Any>): WorkshopAnswer = checkNotNull(
        tools.call(name, JsonObject(values.associate { (key, value) -> key to (value as? JsonElement ?: if (value is Number) JsonPrimitive(value) else JsonPrimitive(value.toString())) }))
    )

    private fun files(vararg entries: Pair<String, Any>) = JsonObject(entries.associate { (path, content) -> path to (content as? JsonElement ?: JsonPrimitive(content.toString())) })

    private fun WorkshopAnswer.string(key: String) = structured?.get(key)?.jsonPrimitive?.content

    private fun WorkshopAnswer.problems() = structured!!["problems"]!!.jsonArray.map { it.jsonObject }
        .map { "${it["file"]!!.jsonPrimitive.content}:${it["line"]!!.jsonPrimitive.content} ${it["message"]!!.jsonPrimitive.content}" }

    private val entry = neri("import { greet } from './lib/greet.js'\nneri.menu({ id: 'greet', title: neri.t('title'), onClick: () => greet() })", "permission ui.menu")
    private val whole = files(
        "mod.js" to entry, "./lib/greet.js" to "export function greet() {\n  return 'hello'\n}\n", "i18n/en.json" to """{"title":"Greet"}""",
        "assets/a.png" to JsonObject(mapOf("base64" to JsonPrimitive("data:image/png;base64," + Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)))))
    )

    private suspend fun installed(): String {
        assertEquals("waiting", call("mod_write", "files" to whole).string("status"))
        return workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu)).id
    }

    private fun paths() = checkNotNull(manager.find(ID)).files.toSet()

    @Test
    fun aPackageIsWrittenReadAndRun() = runBlocking {
        val id = installed()
        assertEquals("the user is told which mod it was", "Test", workshop.actions.value.first().mod)
        assertEquals("4", call("mod_list").structured!!["mods"]!!.jsonArray.single().jsonObject["files"]!!.jsonPrimitive.content)
        val listed = call("mod_files", "id" to id).structured!!["files"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content }
        assertEquals(setOf("mod.js", "lib/greet.js", "i18n/en.json", "assets/a.png"), listed.toSet())
        assertArrayEquals(byteArrayOf(1, 2, 3), manager.file(id, "assets/a.png"))
        assertEquals("hello", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))
        assertEquals("  return 'hello'", call("mod_read", "id" to id, "file" to "/lib/greet.js", "from" to 2, "to" to 2).text)
        assertEquals(entry, call("mod_read", "id" to id).text)
        val outline = call("mod_read", "id" to id, "outline" to true).structured!!["outline"]!!.jsonArray.map { it.jsonObject }
        assertEquals(setOf("mod.js", "lib/greet.js"), outline.map { it["file"]!!.jsonPrimitive.content }.toSet())
        assertTrue("not text" in call("mod_read", "id" to id, "file" to "assets/a.png").text)
        val missing = call("mod_read", "id" to id, "file" to "lib/none.js")
        assertTrue(missing.text, missing.failed && "lib/greet.js" in missing.text)
    }

    @Test
    fun onlyTheNamedFilesChange() = runBlocking {
        val id = installed()
        val before = paths()
        assertEquals("installed", call("mod_write", "id" to id, "files" to files("lib/greet.js" to "export const greet = () => 'new'")).string("status"))
        assertEquals("new", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))
        assertEquals("a script alone replaces the entry", "installed", call("mod_write", "source" to entry.replace("greet()", "greet() + '!'")).string("status"))
        assertEquals("new!", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))
        assertEquals(before, paths())

        val edits = buildJsonArray {
            addJsonObject { put("old_text", " + '!'"); put("new_text", "") }
            addJsonObject { put("file", "lib/greet.js"); put("old_text", "'new'"); put("new_text", "'both'") }
        }
        assertEquals("installed", call("mod_edit", "id" to id, "edits" to edits).string("status"))
        assertEquals("both", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))
        assertEquals("installed", call("mod_undo", "id" to id).string("status"))
        assertEquals("every file goes back", "new!", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))
        assertTrue("no file none.js" in call("mod_edit", "id" to id, "file" to "none.js", "old_text" to "a", "new_text" to "b").text)
        assertTrue("cannot be edited" in call("mod_edit", "id" to id, "file" to "assets/a.png", "old_text" to "a", "new_text" to "b").text)
        assertEquals("unchanged", call("mod_write", "id" to id, "files" to files("mod.js" to call("mod_read", "id" to id).text)).string("status"))
    }

    @Test
    fun filesAreRenamedWithEverythingThatPointsToThem() = runBlocking {
        val id = installed()
        assertEquals("installed", call("mod_rename_file", "id" to id, "from" to "lib/greet.js", "to" to "./lib/words/hello.js").string("status"))
        assertTrue("from './lib/words/hello.js'" in manager.source(id))
        assertEquals("hello", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))

        val used = call("mod_delete_file", "id" to id, "file" to "lib/words/hello.js")
        assertEquals("rejected", used.string("status"))
        assertTrue(used.text, used.problems().any { it.startsWith("mod.js:") && "lib/words/hello.js" in it })
        assertEquals("installed", call("mod_delete_file", "id" to id, "file" to "assets/a.png").string("status"))
        assertEquals(setOf("mod.js", "lib/words/hello.js", "i18n/en.json"), paths())
        for (attempt in listOf(
            call("mod_delete_file", "id" to id, "file" to "mod.js"), call("mod_rename_file", "id" to id, "from" to "mod.js", "to" to "a.js"),
            call("mod_rename_file", "id" to id, "from" to "i18n/en.json", "to" to "lib/words/hello.js"),
            call("mod_rename_file", "id" to id, "from" to "none.js", "to" to "a.js"), call("mod_rename_file", "id" to id, "from" to "i18n/en.json", "to" to "../../en.json")
        )) assertTrue(attempt.text, attempt.failed)
    }

    /** 拆分和合并文件时一次就能换好，检查的也是删掉以后的样子 */
    @Test
    fun aFileWrittenAsNullIsDeletedTogetherWithTheOtherChanges() = runBlocking {
        val id = installed()
        val gone = files("lib/greet.js" to JsonNull)
        val left = call("mod_check", "id" to id, "files" to gone)
        assertTrue(left.text, left.problems().any { it.startsWith("mod.js:") && "lib/greet.js" in it })
        assertEquals("rejected", call("mod_write", "id" to id, "files" to gone).string("status"))

        val merged = files(
            "mod.js" to entry.replace("lib/greet.js", "lib/Greet.js"), "lib/Greet.js" to "export const greet = () => 'merged'",
            "lib/greet.js" to JsonNull, "assets/a.png" to JsonNull
        )
        assertEquals(emptyList<String>(), call("mod_check", "id" to id, "files" to merged).problems())
        assertEquals("installed", call("mod_write", "id" to id, "files" to merged).string("status"))
        assertEquals("merged", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))
        assertEquals(setOf("mod.js", "lib/Greet.js", "i18n/en.json"), paths())
        for (path in listOf("mod.js", "lib/none.js")) assertTrue(path, call("mod_write", "id" to id, "files" to files(path to JsonNull)).failed)
        val fresh = files("mod.js" to entry.replace(ID, "com.example.fresh"), "lib/greet.js" to JsonNull)
        assertTrue("a new mod has nothing to delete", "no file lib/greet.js" in call("mod_write", "files" to fresh).text)
    }

    @Test
    fun problemsNameTheFileAndNothingBrokenIsAskedFor() = runBlocking {
        val broken = JsonObject(whole + ("./lib/greet.js" to JsonPrimitive("export function greet() {\n  return neri.player.explode()\n}\n")))
        val checked = call("mod_check", "files" to broken)
        assertTrue(checked.text, checked.problems().any { it.startsWith("lib/greet.js:2 ") && "explode" in it })
        assertEquals("rejected", call("mod_write", "files" to broken).string("status"))
        assertEquals(emptyList<ModProposal>(), workshop.proposals.value)
        val id = installed()
        assertEquals(emptyList<String>(), call("mod_check", "id" to id).problems())
        val changed = call("mod_check", "id" to id, "files" to files("lib/greet.js" to "export const other = 1"))
        assertTrue(changed.text, changed.problems().any { "does not export \"greet\"" in it })
    }

    @Test
    fun pathsAndRightsAreCheckedLikeAlways() = runBlocking {
        val id = installed()
        for (path in listOf("../../evil.js", "lib/a.exe", "a:b.txt", "lib/greet.js/x.js", "LIB/greet.js")) {
            assertTrue(path, call("mod_write", "id" to id, "files" to files(path to "1")).failed)
        }
        val more = entry.replace(" * @permission ui.menu", " * @permission ui.menu\n * @permission network example.org")
        assertEquals("waiting", call("mod_write", "files" to files("mod.js" to more)).string("status"))
        assertFalse("nothing is granted by the tool", ModPermission.Network in checkNotNull(manager.find(id)).manifest.requestedPermissions)
        workshop.decline(workshop.proposals.value.single())
        assertTrue("An edit cannot change the @id" in call("mod_write", "id" to id, "files" to files("mod.js" to entry.replace(ID, "com.example.other"))).text)

        manager.setAssisted(id, false)
        for (attempt in listOf(
            call("mod_files", "id" to id), call("mod_write", "id" to id, "files" to files("lib/greet.js" to "1")),
            call("mod_rename_file", "id" to id, "from" to "lib/greet.js", "to" to "a.js"), call("mod_delete_file", "id" to id, "file" to "assets/a.png")
        )) assertTrue(attempt.text, attempt.failed)
        assertEquals("rejected", call("mod_write", "files" to files("mod.js" to entry)).string("status"))
        assertTrue("another mod with the same id is checked on its own", call("mod_check", "files" to files("mod.js" to entry)).problems().any { "lib/greet.js" in it })
    }

    @Test
    fun wrongArgumentsAreExplained() = runBlocking {
        fun refused(vararg values: Pair<String, Any>) = assertThrows(WorkshopArgumentException::class.java) { runBlocking { call("mod_write", *values) } }.message.orEmpty()
        assertEquals("files or source is needed", refused())
        assertEquals("Pass files or source, not both", refused("files" to whole, "source" to entry))
        assertTrue("object" in refused("files" to "mod.js"))
        assertTrue("lib/a.js must be a text" in refused("files" to files("lib/a.js" to JsonPrimitive(1))))
        assertTrue("not valid base64" in refused("files" to files("a.png" to JsonObject(mapOf("base64" to JsonPrimitive("a"))))))
        assertTrue("only for editors" in refused("files" to files("jsconfig.json" to "{}")))
        assertTrue("needs mod.js" in call("mod_write", "files" to files("lib/a.js" to "1")).text)
        assertThrows(WorkshopArgumentException::class.java) { runBlocking { call("mod_check") } }
        Unit
    }

    /** 读出来的一段可以原样当作 old_text，换行怎么写的都一样 */
    @Test
    fun longFilesComeInPartsAndWindowsLineEndsDoNotGetInTheWay() = runBlocking {
        val id = installed()
        val long = (1..3_000).joinToString("\r\n") { "// line $it ${"x".repeat(20)}" } + "\r\nexport const greet = () => {\r\n  return 'long'\r\n}"
        assertEquals("installed", call("mod_write", "id" to id, "files" to files("lib/greet.js" to long)).string("status"))
        val first = call("mod_read", "id" to id, "file" to "lib/greet.js").text
        assertTrue(first.length < 61_000)
        val next = checkNotNull(Regex("Read on with \"from\": (\\d+)]$").find(first)).groupValues[1].toInt()
        val second = call("mod_read", "id" to id, "file" to "lib/greet.js", "from" to next).text
        assertTrue(second.take(40), second.startsWith("// line $next "))
        val end = call("mod_read", "id" to id, "file" to "lib/greet.js", "from" to 3_001).text
        assertEquals("installed", call("mod_edit", "id" to id, "file" to "lib/greet.js", "old_text" to end, "new_text" to end.replace("long", "short\\\n")).string("status"))
        assertTrue("return 'short\\\r\n'\r\n}" in checkNotNull(manager.code(id).text("lib/greet.js")))
        val one = "export const greet = () => 1 // " + "y".repeat(70_000)
        call("mod_write", "id" to id, "files" to files("lib/greet.js" to one))
        assertTrue(call("mod_read", "id" to id, "file" to "lib/greet.js").text.length <= 60_001)
    }
}
