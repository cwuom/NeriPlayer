package moe.ouom.neriplayer.mod

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.crash.ModWork
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.mod.store.ModStore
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

class ModManagerTest {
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

    private suspend fun transform(value: JsonElement, timeout: Long, manager: ModManager = this.manager) =
        manager.hooks.transform(ModHook.LoadLyrics, value, timeout) { _, answer -> answer }

    @Test
    fun effectThatTookTheAppDownStaysOffUntilTheUserTriesAgain() = runBlocking {
        harness.install(neri("neri.ui.effect('snow', { shader: 's' })", "permission ui.effect"))
        harness.waitFor("the effect") { manager.appearance.value.layers.isNotEmpty() }
        val effect = manager.appearance.value.layers.single()
        fun onTrial() = ModCrashWatch.cluesOf(IllegalStateException(), onMain = false).active[ModWork.Trial].orEmpty()
        assertTrue(manager.beginEffectTrial(effect))
        assertEquals("a crash right now would be its fault", setOf(ID), onTrial())
        manager.finishEffectTrial(effect, passed = false)
        harness.waitFor("the end of the trial") { onTrial().isEmpty() }
        assertTrue(manager.beginEffectTrial(effect))
        // 没有收尾就重新创建，等于应用在试运行期间退出
        val next = harness.create()
        assertEquals(1, next.mods.value.size)
        harness.waitFor("the verdict") { next.appearance.value.layers.isEmpty() }
        assertTrue(next.logs.of(ID).any { "snow stopped" in it.message })
        next.setEnabled(ID, true)
        harness.waitFor("another chance") { next.appearance.value.layers.isNotEmpty() }
        next.stopEffect(effect, "slow")
        harness.waitFor("the effect to stop") { next.appearance.value.layers.isEmpty() }
    }

    @Test
    fun safeModeDisablesModsWithoutStartingAny() = runBlocking {
        harness.install(neri("neri.menu({ id: 'a', title: 'A', onClick() {} })", "permission ui.menu"))
        // 索引在后台写盘，安全模式读到的是下次启动时磁盘上的样子
        val index = folder.root.resolve("index.json")
        harness.waitFor("the index on disk") { index.exists() && "\"title\":\"A\"" in index.readText() }
        assertEquals(1, disableAllMods(folder.root))
        assertEquals(0, disableAllMods(folder.root))
        val next = harness.create()
        assertFalse(checkNotNull(next.find(ID)).running)
        assertEquals("A", next.find(ID)?.contributions?.menu?.single()?.title)
    }

    @Test
    fun hookTransformsValueAndUndefinedKeepsIt() = runBlocking {
        harness.install(
            neri(
                "neri.hook('lyrics.load', (data) => data.keep ? undefined : { ...data, lyric: data.lyric.toUpperCase() })",
                "permission lyrics.modify"
            )
        )
        assertTrue(manager.hooks.isActive(ModHook.LoadLyrics))
        val changed = transform( buildJsonObject { put("lyric", "héllo 😀") }, 5_000)
        assertEquals("HÉLLO 😀", changed.jsonObject["lyric"].text())
        val kept = buildJsonObject { put("lyric", "abc"); put("keep", true) }
        assertEquals(kept, transform( kept, 5_000))
    }

    @Test
    fun whoeverSeesTheNewListAlsoSeesTheNewHooks() = runBlocking {
        val seen = ArrayList<Boolean>()
        val watching = launch(Dispatchers.Unconfined) { manager.mods.map { manager.hooks.isActive(ModHook.LoadLyrics) }.toList(seen) }
        harness.install(neri("neri.hook('lyrics.load', () => ({ lyric: 'x' }))", "permission lyrics.modify"))
        assertTrue(seen.last())
        manager.setEnabled(ID, false)
        assertFalse("switched off", seen.last())
        manager.setEnabled(ID, true)
        manager.setGranted(ID, ModPermission.LyricsModify, false)
        assertFalse("permission taken back", seen.last())
        watching.cancel()
    }

    @Test
    fun undeclaredOrUngrantedHookIsNeverCalled() = runBlocking {
        harness.install(neri("neri.hook('lyrics.load', () => ({ lyric: 'x' }))"))
        assertFalse(manager.hooks.isActive(ModHook.LoadLyrics))
        harness.install(
            neri("neri.hook('lyrics.load', () => ({ lyric: 'x' }))", "permission lyrics.modify"),
            grants = emptySet()
        )
        assertFalse(manager.hooks.isActive(ModHook.LoadLyrics))
    }

    @Test
    fun revokingPermissionTakesEffectOnTheNextRequest() = runBlocking {
        harness.install(
            neri(
                """
                neri.menu({ id: 'go', title: 'Go', onClick: async () => {
                  try { await neri.player.next(); return 'ok' } catch (error) { return error.code }
                } })
                """.trimIndent(),
                "permission player.control", "permission ui.menu"
            )
        )
        suspend fun click() = manager.call(ID, "menu.go", buildJsonObject { put("song", JsonNull) }, ModPermission.Menu)
        assertEquals("ok", click().text())
        manager.setGranted(ID, ModPermission.PlayerControl, false)
        assertEquals("denied:player.control", click().text())
        assertEquals(listOf("next"), harness.services.calls.toList())
        manager.setGranted(ID, ModPermission.Menu, false)
        assertThrows(IOException::class.java) { runBlocking { click() } }
        Unit
    }

    @Test
    fun grantOutsideTheManifestIsIgnored() = runBlocking {
        harness.install(neri("neri.player.next().catch((error) => console.log('code ' + error.code))"))
        manager.setGranted(ID, ModPermission.PlayerControl, true)
        manager.setEnabled(ID, false)
        manager.setEnabled(ID, true)
        harness.waitFor("denied request") { "code denied:player.control" in harness.log(ID) }
        assertTrue(harness.services.calls.isEmpty())
    }

    @Test
    fun runawayScriptIsHaltedAfterRepeatedTimeoutsWithoutAffectingOthers() = runBlocking {
        harness.install(
            neri("neri.hook('lyrics.load', () => { for (;;) {} })", "permission lyrics.modify")
        )
        val input = buildJsonObject { put("lyric", "a") }
        repeat(3) { attempt ->
            assertEquals(input, transform( input, 15_000))
            harness.waitFor("fault ${attempt + 1}") { harness.log(ID).split("time budget").size > attempt + 1 }
        }
        harness.waitFor("halt") { manager.find(ID)?.halt == ModHalt.Faulty }
        harness.waitFor("hook removal") { !manager.hooks.isActive(ModHook.LoadLyrics) }
        manager.setEnabled(ID, true)
        assertNull(manager.find(ID)?.halt)
    }

    @Test
    fun startupErrorKeepsModInstalledAndLogsTheReason() = runBlocking {
        val mod = harness.install(neri("throw new Error('no luck')"))
        assertTrue(mod.contributions.hooks.isEmpty())
        assertTrue("no luck" in harness.log(ID))
        assertEquals("the switch must not claim it is running", ModHalt.Faulty, mod.halt)
        assertTrue("no luck" in mod.haltMessage)
        assertNull("a corrected version starts clean", harness.install(neri("")).halt)
    }

    private val answers = "neri.menu({ id: 'who', title: 'Who', onClick: () => '%s' })"

    private suspend fun who(manager: ModManager = this.manager) =
        manager.call(ID, "menu.who", buildJsonObject { put("song", JsonNull) }, ModPermission.Menu).text()

    @Test
    fun updateThatCannotBeSavedLeavesTheOldVersionInPlace() = runBlocking {
        harness.install(neri(answers.format("old"), "permission ui.menu"))
        val index = folder.root.resolve("index.json")
        harness.waitFor("the index on disk") { index.exists() && "Who" in index.readText() }
        val saved = index.readText()
        assertTrue(index.delete() && index.resolve("blocked").mkdirs())
        assertThrows(IOException::class.java) { runBlocking { harness.install(neri(answers.format("new"), "permission ui.menu")) } }
        assertEquals("old", who())
        index.deleteRecursively()
        index.writeText(saved)
        assertEquals("the script on disk still matches", "old", who(harness.create()))
    }

    @Test
    fun updateThatCannotBeSavedDoesNotSwitchAStoppedEffectOnAgain() = runBlocking {
        val snow = "neri.ui.effect('snow', { shader: '%s' })"
        harness.install(neri(snow.format("s"), "permission ui.effect"))
        harness.waitFor("the effect") { manager.appearance.value.layers.isNotEmpty() }
        manager.stopEffect(manager.appearance.value.layers.single(), "slow")
        harness.waitFor("the effect to stop") { manager.appearance.value.layers.isEmpty() }
        val index = folder.root.resolve("index.json")
        harness.waitFor("the index on disk") { index.exists() }
        assertTrue(index.delete() && index.resolve("blocked").mkdirs())
        assertThrows(IOException::class.java) { runBlocking { harness.install(neri(snow.format("t"), "permission ui.effect")) } }
        assertTrue(manager.appearance.value.layers.isEmpty())
        // 这时退出应用，下次打开也不能又动起来
        assertTrue("$ID/snow" in folder.root.resolve("effects.json").readText())
        index.deleteRecursively()
        harness.install(neri(snow.format("t"), "permission ui.effect"))
        harness.waitFor("the new version's effect") { manager.appearance.value.layers.isNotEmpty() }
    }

    /** 空间满了时自带模组同步不了，已经装好的还要能用，也不能让等着它们的页面一直等 */
    @Test
    fun modsStillWorkWhenTheBundledOnesCannotBeSynced() = runBlocking {
        harness.install(neri(answers.format("ok"), "permission ui.menu"))
        harness.waitFor("the index on disk") { folder.root.resolve("index.json").run { exists() && "Who" in readText() } }
        // 一个文件夹既读不出来也写不进去
        val stamp = folder.root.resolve("bundle.txt")
        assertTrue(stamp.delete() && stamp.mkdirs())
        val restarted = harness.create()
        assertTrue(restarted.isLoaded)
        // 主界面一出现就会再试一次
        restarted.refreshLanguage()
        assertEquals("ok", who(restarted))
        harness.waitFor("the list for the tabs") { restarted.steadyMods.value.orEmpty().any { it.id == ID } }
    }

    /** 更新写进了磁盘，新脚本还没说自己有什么，应用就关了 */
    @Test
    fun aModThatNeverSaidWhatItHasIsStartedAgain() = runBlocking {
        harness.install(neri(answers.format("ok"), "permission ui.menu"))
        val index = folder.root.resolve("index.json")
        harness.waitFor("the index on disk") { index.exists() && "Who" in index.readText() }
        val records = Json.parseToJsonElement(index.readText()).jsonArray.map { JsonObject(it.jsonObject - "contributions" - "declaredBy") }
        assertFalse("Who" in "$records")
        index.writeText(JsonArray(records).toString())
        val restarted = harness.create()
        harness.waitFor("its menu") { restarted.find(ID)?.contributions?.menu?.singleOrNull()?.title == "Who" }
    }

    /** 有些模组什么也不加，它们说过一次就够了，不能每次打开应用都启动一遍 */
    @Test
    fun aModThatHasNothingToSayIsNotStartedEveryTime() = runBlocking {
        val quiet = harness.install(neri("console.log('started')"))
        assertFalse(quiet.awaitsStart)
        val index = folder.root.resolve("index.json")
        harness.waitFor("the index on disk") { index.exists() && """"declaredBy":"${quiet.sha256}"""" in index.readText() }
        assertFalse(harness.create().find(ID)!!.awaitsStart)
        assertTrue("another version has not run yet", quiet.copy(sha256 = "2").awaitsStart)
        assertFalse(quiet.copy(sha256 = "2", enabled = false).awaitsStart)
    }

    /** 列表读不出来时，磁盘上的脚本不能被当作没有主人的那种盖掉 */
    @Test
    fun nothingIsInstalledWhileTheListCannotBeRead() = runBlocking {
        val old = neri(answers.format("old"), "permission ui.menu")
        harness.install(old)
        val index = folder.root.resolve("index.json")
        harness.waitFor("the index on disk") { index.exists() && "Who" in index.readText() }
        val saved = index.readText()
        assertTrue(index.delete() && index.resolve("blocked").mkdirs())
        val broken = harness.create()
        assertTrue(broken.isLoaded)
        assertThrows(IOException::class.java) {
            runBlocking { broken.inspect(neri(answers.format("new"), "permission ui.menu")).let { broken.install(it, it.manifest.requestedPermissions) } }
        }
        index.deleteRecursively()
        index.writeText(saved)
        assertEquals("old", who(harness.create()))
    }

    @Test
    fun powerLossBetweenScriptAndIndexKeepsTheOldVersion() = runBlocking {
        val (first, old, new) = listOf("first", "old", "new").map { neri(answers.format(it), "permission ui.menu") }
        harness.install(first)
        harness.install(old)
        harness.waitFor("the index on disk") { "Who" in folder.root.resolve("index.json").readText() }
        ModStore(folder.root).run { writeCode(ID, ModPackage.ofScript(new), findCode(ID, ModPackage.ofScript(old).sha256)) }
        val restarted = harness.create()
        assertEquals("old", who(restarted))
        assertEquals("the version before it is still known", first, restarted.previousSource(ID))
    }

    @Test
    fun permissionTakenBackWhileAnUpdateLoadsStaysBack() = runBlocking {
        harness.install(neri("", "permission storage", "permission ui.menu"))
        val preview = manager.inspect(neri("//2", "permission storage", "permission ui.menu"))
        assertFalse(preview.needsConsent)
        manager.setGranted(ID, ModPermission.Storage, false)
        val updated = manager.install(preview, preview.manifest.requestedPermissions)
        assertFalse(updated.isGranted(ModPermission.Storage))
        assertTrue(updated.isGranted(ModPermission.Menu))
    }

    /** 新版还要了别的权限、要重新确认时也一样 */
    @Test
    fun permissionTakenBackStaysBackEvenWhenTheUpdateAsksForMore() = runBlocking {
        harness.install(neri("", "permission storage"))
        val preview = manager.inspect(neri("//2", "permission storage", "permission ui.menu"))
        assertTrue(preview.needsConsent)
        manager.setGranted(ID, ModPermission.Storage, false)
        val updated = manager.install(preview, preview.manifest.requestedPermissions)
        assertFalse(updated.isGranted(ModPermission.Storage))
        assertTrue("the new one was agreed to", updated.isGranted(ModPermission.Menu))
    }

    /** 权限以前收回过，更新时自己又勾上了，新版第一次运行就要能用 */
    @Test
    fun permissionTickedDuringAnUpdateWorksFromTheFirstRun() = runBlocking {
        harness.install(neri("", "permission storage", "permission ui.menu"))
        manager.setGranted(ID, ModPermission.Storage, false)
        val preview = manager.inspect(neri("//2", "permission storage", "permission ui.menu"))
        val updated = manager.install(preview, preview.manifest.requestedPermissions, ticked = setOf(ModPermission.Storage))
        assertTrue(updated.isGranted(ModPermission.Storage))
        assertTrue(updated.isGranted(ModPermission.Menu))
    }

    @Test
    fun settingsChangedTogetherAreAllKept() = runBlocking {
        val keys = List(20) { "s$it" }
        harness.install(neri("", *keys.map { """setting {"key":"$it","type":"switch","title":"$it"}""" }.toTypedArray()))
        keys.map { key -> launch(Dispatchers.Default) { manager.setSetting(ID, key, JsonPrimitive(true)) } }.joinAll()
        assertEquals(keys.toSet(), harness.create().settings(ID).filterValues { it == JsonPrimitive(true) }.keys)
    }

    @Test
    fun modTurnedOffWhileAnotherAnswersIsNotAsked() = runBlocking {
        val body = "neri.hook('lyrics.load', async (data) => { console.log('asked'); if (data.wait) await new Promise((done) => setTimeout(done, 400)); return data })"
        val second = "com.example.zebra"
        harness.install(neri(body, "permission lyrics.modify"))
        harness.install(neri(body, "permission lyrics.modify").replace(ID, second))
        val answer = async { transform(buildJsonObject { put("wait", true) }, 5_000) }
        harness.waitFor("the first mod") { listOf(ID, second).any { "asked" in harness.log(it) } }
        val later = if ("asked" in harness.log(ID)) second else ID
        manager.setEnabled(later, false)
        answer.await()
        assertFalse("asked" in harness.log(later))
    }

    @Test
    fun lateMessagesOfAnEndedRunAreIgnored() = runBlocking {
        harness.install(neri("neri.menu({ id: 'a', title: 'A', onClick() {} })", "permission ui.menu"))
        val ended = harness.connector.outboxes.last()
        harness.install(neri("neri.menu({ id: 'b', title: 'B', onClick() {} })", "permission ui.menu"))
        val before = manager.find(ID)?.contributions
        ended.message("contribute", """{"menu":[{"id":"late","title":"Late"}]}""")
        assertEquals(before, manager.find(ID)?.contributions)
        assertEquals("b", before?.menu?.single()?.id)
    }

    @Test
    fun changingTheLanguageRestartsWhatIsRunning() = runBlocking {
        harness.install(neri("neri.menu({ id: 'a', title: neri.app.language, onClick() {} })", "permission ui.menu"))
        assertEquals("zh", manager.find(ID)?.contributions?.menu?.single()?.title)
        harness.language = "en"
        manager.refreshLanguage()
        harness.waitFor("the new title") { manager.find(ID)?.contributions?.menu?.single()?.title == "en" }
    }

    @Test
    fun accountIsKeptWhenTheSessionCannotBeDeleted() = runBlocking {
        harness.install(neri("", "permission storage"))
        harness.vault.write(ID, "{}")
        harness.vault.full = true
        assertThrows(IOException::class.java) { runBlocking { manager.accounts.logout(ID) } }
        assertThrows(IOException::class.java) { runBlocking { manager.uninstall(ID) } }
        assertEquals("the user can try again", ID, manager.find(ID)?.id)
        harness.vault.full = false
        manager.uninstall(ID)
        assertNull(manager.find(ID))
    }

    @Test
    fun storageSurvivesRestartAndIsLimited() = runBlocking {
        val script = neri(
            """
            neri.menu({ id: 'count', title: 'Count', onClick: async () => {
              const next = ((await neri.storage.get('n')) ?? 0) + 1
              await neri.storage.set('n', next)
              return next
            } })
            neri.menu({ id: 'fill', title: 'Fill', onClick: () =>
              neri.storage.set('big', 'x'.repeat(2000000)).then(() => 'stored', (error) => error.message) })
            """.trimIndent(),
            "permission storage", "permission ui.menu"
        )
        harness.install(script)
        suspend fun click(id: String) =
            manager.call(ID, "menu.$id", buildJsonObject { put("song", JsonNull) }, ModPermission.Menu).text()
        assertEquals("1", click("count"))
        manager.setEnabled(ID, false)
        manager.setEnabled(ID, true)
        assertEquals("2", click("count"))
        assertEquals("storage is full", click("fill"))
    }

    @Test
    fun settingsReachTheModAndRedeclareStaticContent() = runBlocking {
        val speed = """setting {"key":"speed","type":"slider","title":"Speed","default":0.5,"min":0,"max":2}"""
        val script = neri(
            """
            const apply = () => neri.ui.background({ speed: neri.settings.get('speed') })
            apply()
            neri.settings.onChange(apply)
            """.trimIndent(),
            "permission ui.background", speed
        )
        harness.install(script)
        assertEquals(0.5f, manager.find(ID)?.contributions?.ui?.background?.speed)
        manager.setSetting(ID, "speed", JsonPrimitive(1.5))
        harness.waitFor("new background") { manager.find(ID)?.contributions?.ui?.background?.speed == 1.5f }
        assertEquals(JsonPrimitive(1.5), manager.settings(ID)["speed"])
    }

    @Test
    fun loginStoresOnlyWhatTheModReturns() = runBlocking {
        harness.install(
            neri(
                """
                neri.source({
                  name: 'Demo',
                  login: {
                    fields: [{ key: 'user', title: 'User' }, { key: 'password', title: 'Password', type: 'password' }],
                    submit: async ({ user, password }) => {
                      if (password !== 'secret') throw new Error('wrong password')
                      return { name: user, session: { token: 't-' + user } }
                    },
                  },
                  search: async () => ({ items: [await neri.account.session()], hasMore: false }),
                })
                """.trimIndent(),
                "permission account", "permission source"
            )
        )
        val wrong = runCatching { manager.accounts.login(ID, mapOf("user" to "a", "password" to "b"), emptyList()) }
        assertEquals("wrong password", wrong.exceptionOrNull()?.message)
        assertNull(manager.find(ID)?.accountName)
        assertEquals("a", manager.accounts.login(ID, mapOf("user" to "a", "password" to "secret"), emptyList()))
        assertEquals("""{"token":"t-a"}""", harness.vault.sessions[ID])
        val query = buildJsonObject { put("query", "q"); put("page", 1) }
        assertTrue("t-a" in manager.call(ID, "source.search", query, ModPermission.Source).toString())
        manager.accounts.logout(ID)
        assertNull(harness.vault.sessions[ID])
        assertNull(manager.find(ID)?.accountName)
    }

    @Test
    fun updateKeepsOldGrantsAndReportsNewOnes() = runBlocking {
        harness.install(neri("", "permission storage"))
        val preview = manager.inspect(neri("//2", "permission storage", "permission network api.example.com"))
        assertTrue(preview.isUpdate)
        assertEquals(setOf(ModPermission.Network), preview.newPermissions)
        assertEquals(listOf("api.example.com"), preview.newHosts)
    }

    @Test
    fun tamperedScriptOnDiskIsRefused() = runBlocking {
        harness.install(neri("neri.hook('lyrics.load', () => ({ lyric: 'ok' }))", "permission lyrics.modify"))
        manager.setEnabled(ID, false)
        folder.root.resolve("$ID/mod.js").appendText("\n// changed")
        val failure = runCatching { manager.setEnabled(ID, true) }
        assertTrue(failure.isFailure || "digest" in harness.log(ID))
    }

    @Test
    fun nothingStartsUntilAModIsUsedAfterRestart() = runBlocking {
        harness.install(neri("neri.hook('lyrics.load', () => ({ lyric: 'ok' }))", "permission lyrics.modify"))
        harness.waitFor("index") { folder.root.resolve("index.json").exists() && "lyrics.load" in folder.root.resolve("index.json").readText() }
        val before = harness.connector.connections.get()
        val restarted = harness.create()
        assertTrue(restarted.hooks.isActive(ModHook.LoadLyrics))
        assertEquals(before, harness.connector.connections.get())
        transform(manager = restarted, value = buildJsonObject { put("lyric", "") }, timeout = 5_000)
        assertEquals(before + 1, harness.connector.connections.get())
    }

    @Test
    fun deadSandboxFailsPendingCallsAndRecovers() = runBlocking {
        harness.install(
            neri("neri.hook('lyrics.load', (data) => data.wait ? new Promise(() => {}) : { lyric: 'ok' })", "permission lyrics.modify")
        )
        val waiting = async {
            transform( buildJsonObject { put("wait", true) }, 30_000)
        }
        kotlinx.coroutines.delay(200)
        harness.connector.died(emptySet())
        assertEquals(buildJsonObject { put("wait", true) }, withTimeout(5_000) { waiting.await() })
        val answer = transform( buildJsonObject { put("wait", false) }, 5_000)
        assertEquals("ok", answer.jsonObject["lyric"].text())
    }

    /** 脚本把整个进程弄没了的时候，只算在正执行的那个头上，次数多了就停用它 */
    @Test
    fun aModThatKeepsCrashingTheScriptProcessIsTurnedOff() = runBlocking {
        harness.install(neri("neri.hook('lyrics.load', () => ({ lyric: 'ok' }))", "permission lyrics.modify"))
        repeat(3) { attempt ->
            assertEquals("ok", transform(buildJsonObject { put("lyric", "") }, 5_000).jsonObject["lyric"].text())
            harness.connector.died(setOf(ID))
            harness.waitFor("crash ${attempt + 1}") { harness.log(ID).split("script process crashed").size > attempt + 1 }
        }
        harness.waitFor("halt") { manager.haltNews.value.singleOrNull()?.id == ID }
        assertEquals(ModHalt.Faulty, manager.find(ID)?.halt)

        harness.waitFor("the halt on disk") { "\"haltNews\":true" in folder.root.resolve("index.json").readText() }
        val reopened = harness.create()
        harness.waitFor("closing the app does not count as seen") { reopened.haltNews.value.singleOrNull()?.id == ID }
        val shown = manager.haltNews.value
        manager.haltsSeen(shown.map { it.copy(haltMessage = "an earlier one") })
        manager.haltsSeen(emptyList())
        assertEquals("only what was on the screen counts as seen", shown, manager.haltNews.value)
        manager.haltsSeen(shown)
        harness.waitFor("news read") { manager.haltNews.value.isEmpty() }
        assertEquals("it stays off", ModHalt.Faulty, manager.find(ID)?.halt)
        manager.setEnabled(ID, true)
        assertTrue(checkNotNull(manager.find(ID)).switchedOn)
    }

    /** 说不清是谁的时候，宁可这次谁都不记，也不能让好好的模组陪着停用 */
    @Test
    fun nobodyIsBlamedWhenSeveralModsWereRunning() = runBlocking {
        val hook = "neri.hook('lyrics.load', () => ({ lyric: 'ok' }))"
        harness.install(neri(hook, "permission lyrics.modify"))
        harness.install(neri(hook, "permission lyrics.modify").replace(ID, "com.example.second"))
        transform(buildJsonObject { put("lyric", "") }, 5_000)
        // 编辑器正在检查的脚本也在里面运行，它不是装着的模组
        for (running in listOf(setOf(ID, "com.example.second"), setOf(ID, "check"))) {
            val closed = harness.connector.closed.get()
            harness.connector.died(running)
            // 连接在处理途中才关掉，关掉以后重新连上又要等它处理完
            harness.waitFor("the old process is given up") { harness.connector.closed.get() > closed }
            assertEquals("ok", transform(buildJsonObject { put("lyric", "") }, 5_000).jsonObject["lyric"].text())
        }
        assertFalse("script process crashed" in harness.log(ID) + harness.log("com.example.second"))
    }

    /** 有的请求服务器一直不回答，后面的不能跟着排队。切歌以后没人等的那些，也不能一直占到满 */
    @Test
    fun abandonedRequestsMakeRoomForNewOnes() = runBlocking {
        MockWebServer().use { server ->
            val slow = java.util.concurrent.atomic.AtomicInteger()
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse =
                    if (request.url.encodedPath != "/slow") MockResponse.Builder().body("ok").build() else {
                        slow.incrementAndGet()
                        MockResponse.Builder().headersDelay(60, java.util.concurrent.TimeUnit.SECONDS).build()
                    }
            }
            server.start()
            harness.install(neri(
                """
                neri.hook('lyrics.load', async ({ path, count }) => {
                  await new Promise((resolve) => setTimeout(resolve, 1))
                  const answers = await Promise.all(Array.from({ length: count }, () => neri.http.fetch('http://localhost:${server.port}' + path)))
                  return { lyric: answers.at(-1).text() }
                })
                """.trimIndent(),
                "permission lyrics.modify", "permission network localhost:${server.port}", "permission network.lan"
            ))
            fun ask(path: String, count: Int) = buildJsonObject { put("path", path); put("count", count) }
            val waiting = async { transform(ask("/slow", 20), 60_000) }
            harness.waitFor("the slow requests") { slow.get() == 20 }
            assertEquals("ok", transform(ask("/ok", 1), 5_000).jsonObject["lyric"].text())
            val skipped = async { transform(ask("/slow", 12), 60_000) }
            harness.waitFor("as many requests as a mod may have") { slow.get() == 32 }
            assertEquals("everyone is still waiting", ask("/ok", 1), transform(ask("/ok", 1), 5_000))
            skipped.cancelAndJoin()
            assertEquals("ok", transform(ask("/ok", 3), 5_000).jsonObject["lyric"].text())
            assertTrue("whoever still waits is left alone", waiting.isActive)
            waiting.cancel()
        }
    }

    @Test
    fun uninstallRemovesFilesAndSession() = runBlocking {
        harness.install(neri("", "permission storage"))
        harness.vault.write(ID, "{}")
        manager.uninstall(ID)
        assertNull(manager.find(ID))
        assertNull(harness.vault.sessions[ID])
        assertFalse(folder.root.resolve(ID).exists())
    }
}

internal fun kotlinx.serialization.json.JsonElement?.text(): String? = (this as? JsonPrimitive)?.content
