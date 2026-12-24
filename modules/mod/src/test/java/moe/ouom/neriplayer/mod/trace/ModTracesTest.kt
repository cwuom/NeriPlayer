package moe.ouom.neriplayer.mod.trace

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.store.ModStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModTracesTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val server = MockWebServer()
    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager
    private val file get() = File(folder.root, "$ID/trace.json")

    @Before
    fun setUp() {
        HostEngine.require()
        server.start()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
        server.close()
    }

    private suspend fun install(code: String, vararg permissions: String, without: Set<ModPermission> = emptySet()) {
        val preview = manager.inspect(ModTestHarness.neri(code, *permissions.map { "permission $it" }.toTypedArray()))
        manager.install(preview, preview.manifest.requestedPermissions - without)
    }

    private suspend fun tap(item: String = "go") = runCatching { manager.runMenuItem(ID, item, harness.services.song) }

    private suspend fun read(from: ModManager = manager): List<TraceEntry> = from.traces.view(ID).refresh().orEmpty()

    private fun menu(body: String) = "neri.menu({ id: 'go', title: 'Go', onClick: async (song) => {\n$body\n} })"

    @Test
    fun everyRequestNamesItsTargetItsPermissionAndWhatCausedIt() = runBlocking {
        install(
            menu(
                """
                const lists = await neri.library.playlists()
                await neri.library.add(lists[1].id, [song])
                await neri.library.setFavorite(song, false)
                await neri.player.pause()
                await neri.ui.toast('done')
                """
            ), "ui.menu", "library.read", "library.write", "player.control", "ui.toast"
        )
        tap().getOrThrow()
        val trace = read()
        fun only(name: String) = trace.single { it.name == name }
        assertEquals(listOf("歌单 2", 1, "library.write", "menu.go"), only("library.add").run { listOf(subject, items, permission, cause) })
        assertEquals("晴天" to false, only("library.setFavorite").run { subject to on })
        assertEquals(TraceGroup.Change, only("player.pause").group)
        assertEquals(TraceGroup.Screen, only("ui.toast").group)
        assertEquals("晴天" to TraceGroup.Called, only("menu.go").run { subject to group })
        assertEquals("menu.go is finished last", "menu.go", trace.first().name)
        assertTrue(trace.all { it.result == TraceResult.Done && !it.trial })
        assertEquals(5, only(ModTraces.INSTALLED).items)
    }

    /** 网址参数、请求头、表单、存下的数据、提示文字、搜索词和报错原文，哪一样都不能出现在内存或磁盘里 */
    @Test
    fun secretsNeverReachTheTrace() = runBlocking {
        server.enqueue(MockResponse.Builder().body("SECRET").addHeader("Set-Cookie", "SECRET").build())
        val port = server.port
        install(
            menu(
                """
                await neri.http.fetch('http://localhost:$port/SECRET?token=SECRET', { method: 'POST', headers: { Authorization: 'SECRET' }, body: 'password=SECRET' })
                await neri.storage.set('SECRET', 'SECRET')
                await neri.ui.toast('SECRET')
                await neri.http.fetch('SECRET?token=SECRET').catch(() => {})
                await neri.http.fetch('http://localhost:$port/', { headers: { 'X-Key': 'SECRET\n' } }).catch(() => {})
                throw new Error('SECRET')
                """
            ) + "\nneri.hook('search.query', () => { throw new Error('SECRET') })" +
                "\nneri.source({ name: 'S', login: { fields: [{ key: 'p', label: 'P', type: 'password' }], submit: () => { throw new Error('SECRET') } } })",
            "ui.menu", "network localhost:$port", "network.lan", "storage", "ui.toast", "search.modify", "source", "account"
        )
        assertTrue(tap().isFailure)
        manager.hooks.transform(ModHook.SearchQuery, buildJsonObject { put("query", "SECRET") }, 5_000L) { current, _ -> current }
        runCatching { manager.accounts.login(ID, mapOf("p" to "SECRET"), emptyList()) }
        val trace = read()
        assertEquals("localhost:$port", trace.first { it.name == ModTraces.FETCH && it.result == TraceResult.Done }.subject)
        assertTrue(trace.toString(), listOf("menu.go", "search.query", "source.login", "storage.set", "ui.toast").all { name -> trace.any { it.name == name } })
        assertTrue(trace.toString(), trace.single { it.name == "menu.go" }.problem!!.startsWith(TraceProblem.SCRIPT))
        manager.traces.save(ID)
        assertFalse(trace.toString(), "SECRET" in trace.toString())
        assertFalse(file.readText(), "SECRET" in file.readText())
    }

    @Test
    fun refusalsSayWhy() = runBlocking {
        install(
            menu(
                """
                await neri.library.setFavorite(song, true).catch(() => {})
                await neri.http.fetch('https://other.example.com/x').catch(() => {})
                """
            ) + "\nneri.on('player.track', () => neri.ui.copy('x').catch(() => {}))",
            "ui.menu", "library.write", "network api.example.com", "player.read", "ui.share", without = setOf(ModPermission.LibraryWrite)
        )
        manager.hooks.emit(ModHook.TrackChanged) { JsonObject(emptyMap()) }
        harness.waitFor("the refusal") { runBlocking { read() }.any { it.name == "ui.copy" } }
        tap().getOrThrow()
        val refused = read().filter { it.result == TraceResult.Refused }.associateBy(TraceEntry::name)
        assertEquals("library.write" to null, refused.getValue("library.setFavorite").run { permission to problem })
        assertEquals(TraceProblem.OUTSIDE to "other.example.com", refused.getValue(ModTraces.FETCH).run { problem to subject })
        assertEquals("nobody tapped it", TraceProblem.UNASKED, refused.getValue("ui.copy").problem)
        assertTrue("a refused host was never reached", read().none { it.kind == TraceKind.Host })
    }

    /** 没有权限的模组不能借这份记录打听本地歌单叫什么，AI 工具看得到它 */
    @Test
    fun aRefusedRequestLeavesOnlyTheNumberItWasGiven() = runBlocking {
        install(
            menu(
                """
                await neri.library.songs('2').catch(() => {})
                await neri.platform.songs('netease', '2').catch(() => {})
                await neri.platform.playlists('netease')
                await neri.platform.songs('netease', '5')
                await neri.library.songs('5').catch(() => {})
                """
            ), "ui.menu", "platform.read", "library.read", without = setOf(ModPermission.LibraryRead)
        )
        tap().getOrThrow()
        fun subjects(trace: List<TraceEntry>, name: String) = trace.filter { it.name == name }.map { it.subject to it.local }.toSet()
        assertEquals(setOf("2" to false, "5" to false), subjects(read(), "library.songs"))
        assertEquals("a name of the platform is only for that platform", setOf("2" to false, "歌单 5" to false), subjects(read(), "platform.songs"))

        manager.setGranted(ID, ModPermission.LibraryRead, true)
        tap().getOrThrow()
        assertTrue(subjects(read(), "library.songs").contains("歌单 2" to true))
        assertEquals("the same number on a platform is something else", setOf("2", "歌单 5"), subjects(read(), "platform.songs").map { it.first }.toSet())
    }

    /** 做的时候才同意的，名字也要记下来 */
    @Test
    fun aPlaylistIsNamedOnceTheUserAgreed() = runBlocking {
        install(menu("await neri.library.add('2', [song])"), "ui.menu", "library.write", without = setOf(ModPermission.LibraryWrite))
        harness.services.consent = { ModConsentAnswer.Allow }
        tap().getOrThrow()
        assertEquals("歌单 2" to true, read().single { it.name == "library.add" }.run { subject to local })
    }

    /** 清空的时候，前一次保存可能刚拿到内容、还没有写完 */
    @Test
    fun whatWasClearedIsNotWrittenBackByASaveThatWasStillWaiting() = runBlocking {
        install(menu(""), "ui.menu")
        val file = TraceFile(ModStore(File(folder.root, "other"))) { true }
        val traces = ModTraces(file, this, manager::find, { null }, { 0L })
        repeat(5) {
            traces.note(ID, ModTraces.GRANTED)
            val both = synchronized(file) {
                val saving = launch(Dispatchers.Default) { traces.save(ID) }
                Thread.sleep(50)
                val clearing = launch(Dispatchers.Default) { traces.clear(ID) }
                Thread.sleep(50)
                listOf(saving, clearing)
            }
            both.joinAll()
            assertEquals(emptyList<TraceEntry>(), file.read(ID).entries)
        }
    }

    @Test
    fun redirectsAndNewSitesAreListed() = runBlocking {
        val port = server.port
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:$port/b").build())
        server.enqueue(MockResponse.Builder().code(404).build())
        install(menu("await neri.http.fetch('http://localhost:$port/a')"), "ui.menu", "network localhost:$port 127.0.0.1:$port", "network.lan")
        tap().getOrThrow()
        val trace = read()
        assertEquals("127.0.0.1:$port", trace.single { it.name == ModTraces.REDIRECT }.subject)
        assertEquals("@status:404", trace.single { it.name == ModTraces.FETCH }.problem)
        assertEquals(setOf("localhost:$port", "127.0.0.1:$port"), trace.filter { it.kind == TraceKind.Host }.map { it.subject }.toSet())
    }

    /** 播放时不写磁盘。退到后台才写，写的也只是改动、拒绝、新网站和权限变化 */
    /** 名单里写着端口，同一台机器换了端口就是另一个地方 */
    @Test
    fun aRedirectToAnotherPortIsListedToo() = runBlocking {
        val other = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://localhost:${other.port}/b").build())
            other.enqueue(MockResponse.Builder().body("ok").build())
            install(menu("await neri.http.fetch('http://localhost:${server.port}/a')"), "ui.menu", "network localhost:${server.port} localhost:${other.port}", "network.lan")
            tap().getOrThrow()
            assertEquals("localhost:${other.port}", read().single { it.name == ModTraces.REDIRECT }.subject)
        } finally {
            other.close()
        }
    }

    @Test
    fun aRenamedPlaylistGoesByItsNewName() = runBlocking {
        install(
            menu(
                """
                await neri.library.playlists()
                await neri.library.rename('2', '一个长得要被应用截短的名字')
                await neri.library.add('2', [song])
                """
            ), "ui.menu", "library.read", "library.write"
        )
        tap().getOrThrow()
        assertEquals("what the app made of it", "一个长得要被应用截短", read().single { it.name == "library.add" }.subject)
    }

    /** 试运行答完以后定时器才响，那时候做的也还是试运行 */
    @Test
    fun whatATrialDoesLaterIsStillATrial() = runBlocking {
        install(menu("setTimeout(() => neri.storage.set('later', 1), 100)"), "ui.menu", "storage")
        withContext(TraceTrial) { manager.runMenuItem(ID, "go", ModSubject.Song(harness.services.song), ModTrigger.Trial) }
        harness.waitFor("the timer") { manager.traces.holds(ID) && runBlocking { read() }.any { it.name == "storage.set" } }
        assertEquals("menu.go" to true, read().single { it.name == "storage.set" }.run { cause to trial })
        tap().getOrThrow()
        harness.waitFor("the timer of the tap") { runBlocking { read() }.count { it.name == "storage.set" } == 2 }
        assertEquals("a tap is not a trial", setOf(true, false), read().filter { it.name == "storage.set" }.map { it.trial }.toSet())
    }

    @Test
    fun onlyWhatMattersSurvivesARestart() = runBlocking {
        install(
            menu("await neri.library.add('2', [song]); await neri.player.current(); await neri.player.next().catch(() => {})"),
            "ui.menu", "library.write", "player.read", "player.control", without = setOf(ModPermission.PlayerControl)
        )
        tap().getOrThrow()
        assertFalse("nothing is written while it runs", file.exists())
        manager.traces.saveAll()
        harness.waitFor("the file") { file.exists() }
        val written = file.lastModified() to file.readText()
        tap("nothing")
        manager.traces.save(ID)
        assertEquals("nothing new, nothing written", written, file.lastModified() to file.readText())

        val restarted = harness.create()
        harness.clock.addAndGet(60_000L)
        val saved = read(restarted)
        assertEquals(setOf(ModTraces.INSTALLED, "library.add", "player.next"), saved.map(TraceEntry::name).toSet())
        assertEquals("歌单 2", saved.single { it.name == "library.add" }.subject)
        // 接着用时，磁盘里的和内存里的并在一起，不会重复
        restarted.setGranted(ID, ModPermission.PlayerRead, false)
        assertEquals(saved.size + 1, read(restarted).size)
        assertEquals("player.read", read(restarted).first().permission)
        restarted.traces.clear(ID)
        assertTrue(read(restarted).isEmpty())
    }

    @Test
    fun turningItOffFreesTheMemoryAndUninstallingLeavesNothing() = runBlocking {
        install(menu("await neri.player.current()"), "ui.menu", "player.read")
        tap().getOrThrow()
        assertTrue(read().any { it.name == "player.current" })
        manager.setEnabled(ID, false)
        harness.waitFor("the memory to be freed") { !manager.traces.holds(ID) }
        assertEquals(setOf(ModTraces.INSTALLED, ModTraces.DISABLED), read().map(TraceEntry::name).toSet())
        // 停用以后迟到的结果不会又占上内存
        manager.traces.event(ID, "player.track", JsonNull)
        assertFalse(manager.traces.holds(ID))

        manager.uninstall(ID)
        manager.traces.note(ID, ModTraces.REVOKED)
        harness.waitFor("the late note to be dropped") { !manager.traces.holds(ID) }
        assertFalse(file.parentFile!!.exists())
        assertTrue(read().isEmpty())
    }

    @Test
    fun aViewReadsNothingUntilSomethingHappens() = runBlocking {
        install(menu("await neri.player.current()"), "ui.menu", "player.read")
        val view = manager.traces.view(ID)
        assertEquals(1, view.refresh()?.size)
        assertNull(view.refresh())
        tap().getOrThrow()
        assertEquals(3, view.refresh()?.size)
    }

    /** 脚本停下来以后，等着的那次请求记为取消 */
    @Test
    fun abandonedRequestsAreCancelled() = runBlocking {
        install(menu("await neri.http.fetch('http://localhost:${server.port}/slow')"), "ui.menu", "network localhost:${server.port}", "network.lan")
        val waiting = Thread { runBlocking { tap() } }.apply { start() }
        harness.waitFor("the request") { server.requestCount == 1 }
        manager.setGranted(ID, ModPermission.LocalNetwork, false)
        harness.waitFor("the end") { runBlocking { read() }.any { it.name == ModTraces.FETCH && it.result == TraceResult.Cancelled } }
        waiting.join(5_000L)
        assertEquals("network.lan", read().single { it.name == ModTraces.REVOKED }.permission)
    }

    @Test
    fun anUnreadableRecordOnlyHidesWhatIsOlder() = runBlocking {
        install(menu("await neri.player.pause()"), "ui.menu", "player.control")
        assertTrue(file.mkdirs())
        tap()
        assertTrue("what happened since the start is still listed", read().isNotEmpty())
    }
}
