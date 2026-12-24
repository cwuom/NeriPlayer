package moe.ouom.neriplayer.mod.workshop

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.authoring.AppText
import moe.ouom.neriplayer.mod.authoring.LookProblem
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModStage
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.authoring.StageLight
import moe.ouom.neriplayer.mod.authoring.StagePicture
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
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

class WorkshopToolsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private lateinit var harness: ModTestHarness
    private lateinit var workshop: ModWorkshop
    private lateinit var tools: WorkshopTools
    private val stage = FakeStage()

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        workshop = workshop(waitMillis = 0L)
        tools = WorkshopTools(workshop)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private fun workshop(waitMillis: Long): ModWorkshop {
        val declarations = File(System.getProperty("neri.mod.docs"), "neri-mod.d.ts")
        val authoring = ModAuthoring({ if (it == declarations.name) declarations.readText() else HostEngine.runtimeScript(it) }, { "en" })
        return ModWorkshop(harness.manager, authoring, ModTrials(harness.manager, stage), waitMillis)
    }

    private fun source(word: String = "hello", vararg tags: String = arrayOf("permission ui.menu")) = ModTestHarness.neri(
        "neri.menu({ id: 'greet', title: 'Greet', onClick: () => '$word' })\nconsole.log('$word is up')", *tags
    )

    private suspend fun call(name: String, vararg values: Pair<String, String>): WorkshopAnswer =
        checkNotNull(tools.call(name, buildJsonObject { values.forEach { (key, value) -> put(key, value) } }))

    private fun WorkshopAnswer.string(key: String) = structured?.get(key)?.jsonPrimitive?.content

    private fun JsonObject?.strings(key: String) = (this?.get(key) as JsonArray).map { (it as JsonPrimitive).content }

    private suspend fun installed(): String {
        call("mod_write", "source" to source())
        return workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu)).id
    }

    @Test
    fun aNewModWaitsForTheUserAndThenRuns() = runBlocking {
        val first = call("mod_write", "source" to source())
        assertEquals("waiting", first.string("status"))
        assertNull("nothing is installed without the user", harness.manager.find(ModTestHarness.ID))
        assertEquals(listOf(ModTestHarness.ID), call("mod_list").structured.strings("waitingForUser"))

        workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu))
        val list = call("mod_list")
        assertEquals(emptyList<String>(), list.structured.strings("waitingForUser"))
        val mod = list.structured!!["mods"]!!.jsonArray.single().jsonObject
        assertEquals(listOf("menu.greet"), mod.strings("parts"))
        assertEquals("true", mod["running"]!!.jsonPrimitive.content)

        val run = call("mod_run", "id" to ModTestHarness.ID, "part" to "menu.greet")
        assertEquals("hello", run.string("value"))
        assertTrue(call("mod_logs", "id" to ModTestHarness.ID).text, "hello is up" in call("mod_logs", "id" to ModTestHarness.ID).text)
        assertEquals(source(), call("mod_read", "id" to ModTestHarness.ID).text)
    }

    /** AI 看得到自己写的模组真正做了什么，看不到内容，也不能借它打听歌单叫什么 */
    @Test
    fun theActivityShowsWhatReallyHappened() = runBlocking {
        val code = "neri.menu({ id: 'go', title: 'Go', onClick: async (song) => { await neri.library.add('2', [song]); await neri.ui.toast('SECRET').catch(() => {}) } })"
        call("mod_write", "source" to ModTestHarness.neri(code, "permission ui.menu", "permission library.write", "permission ui.toast"))
        workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu, ModPermission.LibraryWrite))
        call("mod_run", "id" to ModTestHarness.ID, "part" to "menu.go")
        val all = call("mod_trace", "id" to ModTestHarness.ID)
        val added = all.structured!!["trace"]!!.jsonArray.map { it.jsonObject }.single { it["name"]!!.jsonPrimitive.content == "library.add" }
        assertEquals("menu.go" to "1", added["during"]!!.jsonPrimitive.content to added["songs"]!!.jsonPrimitive.content)
        assertFalse(all.text, "SECRET" in all.text || "歌单 2" in all.text)
        val refused = call("mod_trace", "id" to ModTestHarness.ID, "only" to "refused").structured!!["trace"]!!.jsonArray.single().jsonObject
        assertEquals("ui.toast" to "refused", refused["name"]!!.jsonPrimitive.content to refused["result"]!!.jsonPrimitive.content)
        assertThrows(WorkshopArgumentException::class.java) { runBlocking { call("mod_trace", "id" to ModTestHarness.ID, "only" to "everything") } }
        val run = harness.manager.traces.view(ModTestHarness.ID).refresh().orEmpty().single { it.name == "menu.go" }
        assertTrue("a run by a tool is not a tap", run.trial)
    }

    /** 平台歌单的名字是模组自己读到的，本地歌单的是应用查到的。编号相同也不能把后者带出去 */
    @Test
    fun theActivityHidesNamesOfTheLibraryWhereverTheyWouldShow() = runBlocking {
        val code = """
            neri.menu({ id: 'go', title: 'Go', onClick: async (song) => {
              await neri.platform.playlists('netease')
              await neri.library.add('2', [song])
              await neri.library.songs('2').catch(() => {})
              await neri.platform.songs('netease', '2').catch(() => {})
              await neri.platform.songs('netease', '5')
            } })
        """.trimIndent()
        val permissions = listOf("ui.menu", "library.read", "library.write", "platform.read")
        call("mod_write", "source" to ModTestHarness.neri(code, *permissions.map { "permission $it" }.toTypedArray()))
        workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu, ModPermission.LibraryWrite, ModPermission.PlatformRead))
        assertNull(call("mod_run", "id" to ModTestHarness.ID, "part" to "menu.go").string("error"))
        val hidden = call("mod_trace", "id" to ModTestHarness.ID).text
        assertTrue(hidden, "歌单 5" in hidden && "歌单 2" !in hidden)
        harness.manager.setGranted(ModTestHarness.ID, ModPermission.LibraryRead, true)
        assertTrue("歌单 2" in call("mod_trace", "id" to ModTestHarness.ID).text)
    }

    /** 接口名写错的脚本跑起来必然出错，不该拿去问用户 */
    @Test
    fun codeThatCannotRunNeverReachesTheUser() = runBlocking {
        val invented = call("mod_write", "source" to source() + "\nneri.player.explode()")
        assertEquals("rejected", invented.string("status"))
        assertTrue(invented.text, "explode" in invented.text)
        assertTrue(workshop.proposals.value.isEmpty())
    }

    @Test
    fun theAnswerArrivesWhileTheUserDecides() = runBlocking {
        workshop = workshop(waitMillis = 20_000L)
        tools = WorkshopTools(workshop)
        val writing = async { call("mod_write", "source" to source()) }
        harness.waitFor("the request") { workshop.proposals.value.isNotEmpty() }
        workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu))
        assertEquals("installed", writing.await().string("status"))

        val asking = async { call("mod_write", "source" to source("bye", "permission ui.menu", "permission player.control")) }
        harness.waitFor("the second request") { workshop.proposals.value.isNotEmpty() }
        workshop.decline(workshop.proposals.value.single())
        assertEquals("declined", asking.await().string("status"))
        assertEquals("the old source stays", source(), call("mod_read", "id" to ModTestHarness.ID).text)
    }

    @Test
    fun ordinaryChangesRunAtOnceButNewRightsAreAskedFor() = runBlocking {
        val id = installed()
        val edited = call("mod_edit", "id" to id, "old_text" to "=> 'hello'", "new_text" to "=> 'changed'")
        assertEquals(edited.text, "installed", edited.string("status"))
        assertTrue("only new lines are returned", edited.structured!!["logs"]!!.jsonArray.size == 1)
        assertEquals("changed", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))
        assertEquals("unchanged", call("mod_write", "source" to call("mod_read", "id" to id).text).string("status"))

        assertEquals("waiting", call("mod_write", "source" to source("x", "permission ui.menu", "permission network example.com")).string("status"))
        workshop.decline(workshop.proposals.value.single())
        assertEquals(listOf("ui.menu"), harness.manager.find(id)!!.manifest.permissions)

        harness.manager.setGranted(id, ModPermission.Menu, false)
        assertEquals("installed", call("mod_write", "source" to source("again")).string("status"))
        assertFalse("a permission the user took away stays away", harness.manager.find(id)!!.isGranted(ModPermission.Menu))
        assertEquals(listOf("ui.menu"), call("mod_list").structured!!["mods"]!!.jsonArray.single().jsonObject.strings("deniedPermissions"))
        assertTrue("not granted" in call("mod_run", "id" to id, "part" to "menu.greet").string("error").orEmpty())
    }

    @Test
    fun modsThatWereNotSharedStayOutOfReach() = runBlocking {
        val id = harness.install(source()).id
        assertEquals("1", call("mod_list").string("notShared"))
        assertFalse("the name is not given away", id in call("mod_list").text)
        val attempts = listOf(
            call("mod_read", "id" to id), call("mod_logs", "id" to id), call("mod_run", "id" to id, "part" to "menu.greet"),
            call("mod_edit", "id" to id, "old_text" to "hello", "new_text" to "x"), call("mod_write", "source" to source("taken over")),
            call("mod_undo", "id" to id), call("mod_settings", "id" to id), call("mod_storage", "id" to id), call("mod_preview", "id" to id),
            call("mod_check", "id" to id)
        )
        assertTrue(attempts.all(WorkshopAnswer::failed))
        assertEquals(source(), harness.manager.source(id))

        harness.manager.setAssisted(id, true)
        assertFalse(call("mod_read", "id" to id).failed)
        harness.manager.setAssisted(id, false)
        assertTrue(call("mod_read", "id" to id).failed)
    }

    @Test
    fun aModTheUserTurnedOffStaysOff() = runBlocking {
        val id = installed()
        harness.manager.setEnabled(id, false)
        val written = call("mod_write", "source" to source("later"))
        assertEquals("installed", written.string("status"))
        assertTrue(written.string("next").orEmpty(), "turned this mod off" in written.string("next").orEmpty())
        assertFalse(harness.manager.find(id)!!.running)
        assertTrue(call("mod_run", "id" to id, "part" to "menu.greet").failed)
    }

    @Test
    fun brokenSourceIsExplainedAndNeverInstalled() = runBlocking {
        val cases = mapOf(
            source().replace("onClick: ()", "onClick: (") to "error",
            source().replace("@id ${ModTestHarness.ID}", "@id X") to "The header is not valid",
            source("hello", "permission ui.menu", "setting speed slider 1") to "InvalidSetting: speed slider 1. Write each setting as JSON",
            source().replace("});", "})").replace("})", "}）") to "Chinese punctuation"
        )
        for ((script, expected) in cases) {
            val answer = call("mod_write", "source" to script)
            assertEquals(answer.text, "rejected", answer.string("status"))
            assertTrue(answer.text, expected in answer.text)
        }
        val typo = call("mod_check", "source" to source().replace("neri.menu", "neri.menuu"))
        assertTrue(typo.text, "did you mean menu?" in typo.text)
        assertTrue(call("mod_write", "source" to "/** @name LX */\nlx.on('request', () => {})").failed)
        assertEquals(emptyList<ModProposal>(), workshop.proposals.value)
    }

    @Test
    fun editsMustBeExact() = runBlocking {
        val id = installed()
        assertTrue("not found" in call("mod_edit", "id" to id, "old_text" to "nowhere", "new_text" to "").text)
        assertTrue("occurs 2 times" in call("mod_edit", "id" to id, "old_text" to "hello", "new_text" to "x").text)
        assertEquals("installed", call("mod_edit", "id" to id, "old_text" to "hello", "new_text" to "x", "replace_all" to "true").string("status"))
        assertThrows(WorkshopArgumentException::class.java) { runBlocking { call("mod_edit", "id" to id) } }
        val misspelled = assertThrows(WorkshopArgumentException::class.java) { runBlocking { call("mod_storage", "id" to id, "clear" to "true") } }
        assertEquals("mod_storage has no argument \"clear\". Its arguments: id, action, key, value", misspelled.message)
        assertNull(tools.call("mod_format_disk", JsonObject(emptyMap())))
    }

    @Test
    fun onlyTheLatestVersionWaitsAndClosingClearsAll() = runBlocking {
        call("mod_write", "source" to source("one"))
        call("mod_write", "source" to source("two"))
        call("mod_write", "source" to source("two"))
        assertEquals(source("two"), workshop.proposals.value.single().preview.script)
        for (index in 1..4) call("mod_write", "source" to source().replace(ModTestHarness.ID, "com.example.n$index"))
        assertTrue(call("mod_write", "source" to source().replace(ModTestHarness.ID, "com.example.n5")).failed)
        workshop.close()
        assertEquals(emptyList<ModProposal>(), workshop.proposals.value)
    }

    @Test
    fun theGuideAndTheListOfWorkAreReadable() = runBlocking {
        val guide = call("mod_guide").text
        assertTrue("neri.http" in guide && "player.control" in guide)
        for (key in WorkshopLibrary.EXAMPLES) assertTrue(key, "@neri 1" in call("mod_guide", "example" to key).text)
        assertTrue(call("mod_guide", "example" to "lx").failed)
        installed()
        val latest = workshop.actions.value.first()
        assertEquals("mod_write" to "Test", latest.tool to latest.mod)
    }

    @Test
    fun everyToolSaysWhatItTakesAndWhetherItChangesAnything() {
        val tools = WorkshopTools.DEFINITIONS.map { it.jsonObject }
        assertEquals(WorkshopTools.NAMES, tools.map { it["name"]!!.jsonPrimitive.content })
        assertEquals(
            listOf(
                "mod_guide", "mod_api", "mod_icon", "mod_texts", "mod_list", "mod_read", "mod_files", "mod_check", "mod_write",
                "mod_edit", "mod_rename_file", "mod_delete_file", "mod_undo",
                "mod_run", "mod_logs", "mod_trace", "mod_preview", "mod_settings", "mod_storage"
            ), WorkshopTools.NAMES
        )
        val writing = tools.filter { it["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.content == "false" }
        assertEquals(
            setOf("mod_write", "mod_edit", "mod_rename_file", "mod_delete_file", "mod_undo", "mod_run", "mod_settings", "mod_storage"),
            writing.map { it["name"]!!.jsonPrimitive.content }.toSet()
        )
        for (tool in tools) assertTrue(tool.toString(), tool["description"]!!.jsonPrimitive.content.length > 40)
    }

    // ---------- 查资料 ----------

    @Test
    fun theApiCanBeLookedUpByNameByGroupAndByWords() = runBlocking {
        val all = call("mod_api").text
        assertTrue(all, "neri.player.enqueue" in all && "playback.resolve" in all && "@setting" in all)

        val one = call("mod_api", "query" to "neri.player.enqueue").text
        assertTrue(one, "@permission player.control" in one && "next: " in one)
        assertTrue("the example is a whole mod", "@neri 1" in one && "@permission player.control" in one.substringAfter("```js"))
        assertEquals("the end of a name is enough", one, call("mod_api", "query" to "player.enqueue").text)

        assertTrue("neri.ui.effect" in call("mod_api", "query" to "looks").text)
        assertTrue("words in Chinese work too", "lyrics.load" in call("mod_api", "query" to "歌词").text)
        assertTrue("a whole wish finds what comes closest", "neri.ui.background" in call("mod_api", "query" to "极光动态背景").text)
        assertTrue("notification.text" in call("mod_api", "query" to "bluetooth").text)
        val nothing = call("mod_api", "query" to "fingerprint keyboard")
        assertTrue(nothing.text, nothing.failed && "instead of inventing" in nothing.text)
    }

    @Test
    fun iconsAreReadyToPaste() = runBlocking {
        val found = call("mod_icon", "query" to "star").structured!!["icons"]!!.jsonArray
        val key = found.first().jsonObject["key"]!!.jsonPrimitive.content
        val code = call("mod_icon", "key" to key, "slot" to "nav.home").string("code").orEmpty()
        assertTrue(code, code.startsWith("neri.ui.icon('nav.home', {") && "selected:" in code)
        val own = call("mod_icon", "svg" to "<svg viewBox=\"0 0 48 48\"><path d=\"M0 0H48V48Z\"/></svg>")
        assertEquals("@icon M0 0H24V24Z", own.string("header"))
        assertTrue(own.string("menuItem").orEmpty().startsWith("icon: {"))
        assertTrue(call("mod_icon", "key" to "nothing-like-this").failed)
        assertTrue("transforms" in call("mod_icon", "svg" to "<svg viewBox=\"0 0 24 24\"><path transform=\"scale(2)\" d=\"M0 0H1\"/></svg>").text)
    }

    @Test
    fun documentsCanBeReadOneByOne() {
        val documents = tools.library.documents()
        assertEquals("no address twice", documents.size, documents.map(WorkshopDocument::uri).toSet().size)
        documents.forEach { document -> assertTrue(document.uri, checkNotNull(tools.library.document(document.uri)).read().length > 100) }
        assertNull(tools.library.document("neri-mod://mods/${ModTestHarness.ID}"))
    }

    @Test
    fun promptsAskForWhatTheyNeed() {
        val fix = WorkshopPrompt.ALL.single { it.name == "fix_mod" }
        assertTrue("mod_logs" in fix.fill(mapOf("id" to "a.b")) && "a.b" in fix.fill(mapOf("id" to "a.b")))
        assertThrows(WorkshopArgumentException::class.java) { fix.fill(mapOf("problem" to "silence")) }
        WorkshopPrompt.ALL.forEach { assertTrue(it.name, "mod_guide" in it.fill(it.arguments.associate { argument -> argument.name to "x.y" })) }
    }

    // ---------- 读写 ----------

    private suspend fun ask(name: String, arguments: JsonObject) = checkNotNull(tools.call(name, arguments))

    @Test
    fun longFilesAreReadInPieces() = runBlocking {
        val id = installed()
        assertEquals("* @neri 1", ask("mod_read", buildJsonObject { put("id", id); put("from", 2); put("to", 2) }).text.trim())
        val outline = ask("mod_read", buildJsonObject { put("id", id); put("outline", true) }).structured!!["outline"]!!.jsonArray
        assertTrue(outline.toString(), "\"line\":7,\"kind\":\"registration\",\"name\":\"menu\"" in outline.toString())
        assertTrue(ask("mod_read", buildJsonObject { put("id", id); put("from", 900) }).failed)
    }

    @Test
    fun severalPlacesChangeTogetherOrNotAtAll() = runBlocking {
        val id = installed()
        fun edits(vararg pairs: Pair<String, String>) = buildJsonObject {
            put("id", id)
            putJsonArray("edits") { pairs.forEach { (old, new) -> addJsonObject { put("old_text", old); put("new_text", new) } } }
        }
        val failed = ask("mod_edit", edits("'Greet'" to "'Hi'", "nowhere" to ""))
        assertTrue(failed.text, failed.failed && "edit 2" in failed.text)
        assertEquals("nothing was changed", source(), call("mod_read", "id" to id).text)
        assertEquals("installed", ask("mod_edit", edits("'Greet'" to "'Hi'", "=> 'hello'" to "=> 'bye'")).string("status"))
        assertEquals("bye", call("mod_run", "id" to id, "part" to "menu.greet").string("value"))

        assertEquals("installed", call("mod_undo", "id" to id).string("status"))
        assertEquals(source(), call("mod_read", "id" to id).text)
    }

    /** 撤掉的权限不能靠换回旧版本拿回来 */
    @Test
    fun goingBackDoesNotBringAPermissionBack() = runBlocking {
        val id = installed()
        call("mod_write", "source" to source().replace(" * @permission ui.menu\n", "").replace(Regex("neri\\.menu.*\n"), ""))
        assertEquals(emptyList<String>(), harness.manager.find(id)!!.manifest.permissions)
        assertEquals("waiting", call("mod_undo", "id" to id).string("status"))
    }

    @Test
    fun anEditCannotTurnIntoAnotherMod() = runBlocking {
        val id = installed()
        val renamed = call("mod_edit", "id" to id, "old_text" to "@id $id", "new_text" to "@id com.example.other")
        assertTrue(renamed.text, renamed.failed && "cannot change the @id" in renamed.text)
        assertTrue(workshop.proposals.value.isEmpty())
    }

    /** 等用户点头的时候，用户自己改了代码，不能被旧的那份盖掉 */
    @Test
    fun whatTheUserWroteInTheMeantimeStays() = runBlocking {
        val id = installed()
        assertEquals("waiting", call("mod_edit", "id" to id, "old_text" to "@permission ui.menu", "new_text" to "@permission ui.menu\n * @permission ui.toast").string("status"))
        harness.manager.install(harness.manager.inspectEdit(id, source("mine")), setOf(ModPermission.Menu), assisted = true)
        val proposal = workshop.proposals.value.single()
        val refusal = assertThrows(WorkshopRefusal::class.java) { runBlocking { workshop.approve(proposal, setOf(ModPermission.Menu)) } }
        assertTrue(refusal.message.orEmpty(), "changed in the meantime" in refusal.message.orEmpty())
        assertEquals(source("mine"), harness.manager.source(id))
        assertThrows("one answer is enough", WorkshopRefusal::class.java) { runBlocking { workshop.approve(proposal, emptySet()) } }
        Unit
    }

    /** 整个重写的也一样，用户在手机上改过代码、权限，或者自己先装了一个，都要重新来过 */
    @Test
    fun anApprovalOnlyCoversWhatWasThere() = runBlocking {
        fun refused() = assertThrows(WorkshopRefusal::class.java) {
            runBlocking { workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu, ModPermission.Toast)) }
        }.message.orEmpty()
        val wider = source("wider", "permission ui.menu", "permission ui.toast")
        call("mod_write", "source" to source())
        harness.manager.install(harness.manager.inspect(source("mine")), setOf(ModPermission.Menu), assisted = true)
        assertTrue("changed in the meantime" in refused())

        call("mod_write", "source" to wider)
        harness.manager.install(harness.manager.inspectEdit(ModTestHarness.ID, source("again")), setOf(ModPermission.Menu))
        assertTrue("changed in the meantime" in refused())
        assertEquals(source("again"), harness.manager.source(ModTestHarness.ID))

        call("mod_write", "source" to wider)
        harness.manager.setGranted(ModTestHarness.ID, ModPermission.Menu, false)
        assertTrue("permissions" in refused())
        call("mod_write", "source" to wider)
        assertEquals(wider, workshop.approve(workshop.proposals.value.single(), emptySet()).let { harness.manager.source(it.id) })
    }

    /** 没装成的原因各不相同，不能都说成用户拒绝了 */
    @Test
    fun theToolLearnsWhyNothingWasInstalled() = runBlocking {
        workshop = workshop(waitMillis = 60_000L)
        tools = WorkshopTools(workshop)
        val first = async { call("mod_write", "source" to source("one")) }
        harness.waitFor("the first request") { workshop.proposals.value.isNotEmpty() }
        val second = async { call("mod_write", "source" to source("two")) }
        assertTrue("newer version" in first.await().text)
        harness.waitFor("the second request") { workshop.proposals.value.any { it.preview.script == source("two") } }
        workshop.decline(workshop.proposals.value.single())
        assertEquals("declined", second.await().string("status"))
    }

    @Test
    fun repeatedReplacementsCannotGrowWithoutEnd() = runBlocking {
        val id = installed()
        val doubling = buildJsonObject {
            put("id", id)
            put("edits", JsonArray(List(40) { buildJsonObject { put("old_text", "hello"); put("new_text", "hellohello"); put("replace_all", true) } }))
        }
        assertTrue("too large" in ask("mod_edit", doubling).text)
    }

    @Test
    fun switchingOffStopsWhatIsRunning() = runBlocking {
        workshop = workshop(waitMillis = 60_000L)
        tools = WorkshopTools(workshop)
        val writing = async { call("mod_write", "source" to source()) }
        harness.waitFor("the request") { workshop.proposals.value.isNotEmpty() }
        workshop.close()
        assertTrue("turned off" in writing.await().text)
        assertTrue(call("mod_list").failed)
        workshop.reopen()
        assertFalse(call("mod_list").failed)
    }

    // ---------- 试运行 ----------

    /** AI 工具断开以后，它打开的弹窗不能留在手机上 */
    @Test
    fun aDisconnectedToolTakesItsDialogAlong() = runBlocking {
        call("mod_write", "source" to ModTestHarness.neri(
            "neri.menu({ id: 'ask', title: 'Ask', onClick: () => neri.ui.dialog({ title: 'Sure?' }) })", "permission ui.menu", "permission ui.dialog"
        ))
        val id = workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu, ModPermission.Dialog)).id
        harness.services.nobodyAnswers = true
        val running = launch { call("mod_run", "id" to id, "part" to "menu.ask") }
        harness.waitFor("the dialog") { harness.services.dialogs.isNotEmpty() }
        running.cancelAndJoin()
        harness.waitFor("the dialog to close") { "closed:Sure?" in harness.services.calls }
    }

    /** 事件平时只管通知。试的时候要等处理完，写错了当场就看得到 */
    @Test
    fun aTriedEventIsFinishedWhenTheAnswerComes() = runBlocking {
        call("mod_write", "source" to ModTestHarness.neri(
            "neri.on('player.track', async () => { await new Promise((next) => setTimeout(next, 50)); console.log('done'); throw new Error('broken') })",
            "permission player.read"
        ))
        val id = workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.PlayerRead)).id
        val logs = call("mod_run", "id" to id, "part" to "player.track").structured!!["logs"].toString()
        assertTrue(logs, "done" in logs && "broken" in logs)
    }

    @Test
    fun otherSituationsCanBeTried() = runBlocking {
        call("mod_write", "source" to ModTestHarness.neri(
            "neri.hook('playback.resolve', ({ song, reason }) => reason === 'unavailable' ? { url: 'https://cdn.example.com/' + song.id } : undefined)",
            "permission playback.modify", "permission network cdn.example.com"
        ))
        val id = workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.PlaybackModify, ModPermission.Network)).id
        assertEquals("null", call("mod_run", "id" to id, "part" to "playback.resolve").string("value"))
        val other = ask("mod_run", buildJsonObject {
            put("id", id)
            put("part", "playback.resolve")
            putJsonObject("input") {
                put("reason", "unavailable")
                putJsonObject("song") { put("source", "netease"); put("id", "186016"); put("title", "Song") }
            }
        })
        assertTrue(other.text, "https://cdn.example.com/186016" in other.text)
        val unknown = ask("mod_run", buildJsonObject {
            put("id", id)
            put("part", "playback.resolve")
            putJsonObject("input") { putJsonObject("song") { put("source", "nowhere"); put("id", "1") } }
        })
        assertTrue(unknown.text, "not usable" in unknown.string("error").orEmpty())
    }

    @Test
    fun pagesAndTheirEntriesAreListedAndCanBeTried() = runBlocking {
        call("mod_write", "source" to ModTestHarness.neri(
            """
            neri.ui.page({ id: 'notes', title: 'Notes', load: ({ icon }) => ['icon ' + icon] })
            neri.ui.button({ id: 'open', place: 'home.top', title: 'Notes', page: 'notes' })
            neri.ui.tab({ place: 'library', page: 'notes' })
            """,
            "permission ui.page", "permission ui.bar"
        ))
        val id = workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Page, ModPermission.Bar)).id
        val listed = call("mod_list").structured!!["mods"]!!.jsonArray.single().jsonObject
        assertEquals(listOf("button open in home.top opens page notes", "tab notes in library shows page notes"), listed.strings("pageEntries"))
        val seen = ask("mod_run", buildJsonObject {
            put("id", id)
            put("part", "page.notes")
            putJsonObject("input") { putJsonObject("params") { put("icon", "stays as it is") } }
        })
        assertTrue(seen.text, "icon stays as it is" in seen.text)
    }

    @Test
    fun settingsOnlyTakeWhatTheUserCouldChoose() = runBlocking {
        val setting = """setting {"key":"size","type":"slider","title":"Size","min":1,"max":3,"default":2}"""
        call("mod_write", "source" to source("hello", "permission ui.menu", setting))
        val id = workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Menu)).id
        fun change(value: JsonPrimitive) = buildJsonObject { put("id", id); put("key", "size"); put("value", value) }
        val before = call("mod_settings", "id" to id).structured!!["settings"]!!.jsonArray.single().jsonObject
        assertEquals("2", before["value"]!!.jsonPrimitive.content)
        assertFalse(ask("mod_settings", change(JsonPrimitive(3))).failed)
        assertEquals(3.0, harness.manager.settings(id)["size"]!!.double, 0.0)
        assertTrue("from 1.0 to 3.0" in ask("mod_settings", change(JsonPrimitive(9))).text)
        assertTrue(ask("mod_settings", change(JsonPrimitive("3"))).failed)
        assertTrue(call("mod_settings", "id" to id, "key" to "colour", "value" to "red").failed)
    }

    @Test
    fun savedDataCanBeReadAndReset() = runBlocking {
        val id = installed()
        ask("mod_storage", buildJsonObject { put("id", id); put("action", "set"); put("key", "count"); put("value", 3) })
        ask("mod_storage", buildJsonObject { put("id", id); put("action", "set"); put("key", "old"); put("value", "x") })
        val kept = call("mod_storage", "id" to id, "action" to "remove", "key" to "old").structured!!["values"]!!.jsonObject
        assertEquals("""{"count":3}""", kept.toString())
        val large = buildJsonObject { put("id", id); put("action", "set"); put("key", "big"); put("value", "x".repeat(1024 * 1024)) }
        assertTrue("the limit of 1 MB holds here too", ask("mod_storage", large).failed)
        assertEquals("{}", call("mod_storage", "id" to id, "action" to "clear").structured!!["values"].toString())
    }

    // ---------- 外观 ----------

    /** 着色器写错在哪一行，要换算成脚本里的行号 */
    @Test
    fun shadersAreCheckedWhenTheyAreSaved() = runBlocking {
        val shader = "\n  half4 main(float2 p) {\n    return nope;\n  }"
        val script = ModTestHarness.neri("neri.ui.effect('glow', { slot: 'player.overlay', shader: `$shader` })", "permission ui.effect")
        stage.found = listOf(LookProblem("effect glow does not compile: error: 3: unknown identifier 'nope'", shader))
        call("mod_write", "source" to script)
        val id = workshop.approve(workshop.proposals.value.single(), setOf(ModPermission.Effect)).id
        val line = script.lines().indexOfFirst { "nope" in it } + 1
        val logged = call("mod_logs", "id" to id).text
        assertTrue(logged, "unknown identifier" in logged && "mod.js:$line" in logged)

        val again = call("mod_edit", "id" to id, "old_text" to "return nope", "new_text" to "return half4(0)")
        assertTrue(again.string("next").orEmpty(), "errors in logs" in again.string("next").orEmpty())
        stage.found = emptyList()
        assertTrue("mod_preview" in call("mod_edit", "id" to id, "old_text" to "half4(0)", "new_text" to "half4(1)").string("next").orEmpty())
    }

    @Test
    fun picturesOnlyShowSharedMods() = runBlocking {
        val id = installed()
        val picture = ask("mod_preview", buildJsonObject { put("id", id); put("seconds", 2.5); put("dark", true); put("date", "2027-02-06") })
        assertEquals("picture of $id", picture.jpeg?.decodeToString())
        assertEquals("2.5 true 2027-02-06", with(checkNotNull(stage.light)) { "$seconds $dark $date" })
        assertThrows(WorkshopArgumentException::class.java) { runBlocking { call("mod_preview", "id" to id, "date" to "tomorrow") } }
        harness.manager.setAssisted(id, false)
        assertTrue(call("mod_preview", "id" to id).failed)
        assertEquals("home_greeting", call("mod_texts", "query" to "hello").structured!!["texts"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
    }

    internal class FakeStage : ModStage {
        var found = emptyList<LookProblem>()
        var light: StageLight? = null

        override suspend fun problems(mod: InstalledMod) = found
        override suspend fun picture(mod: InstalledMod, light: StageLight): StagePicture {
            this.light = light
            return StagePicture("picture of ${mod.id}".encodeToByteArray(), emptyList())
        }

        override suspend fun texts(query: String) = listOf(AppText("home_greeting", query))
    }
}
