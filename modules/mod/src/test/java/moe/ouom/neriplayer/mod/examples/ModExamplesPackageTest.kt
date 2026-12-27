package moe.ouom.neriplayer.mod.examples

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.plain
import moe.ouom.neriplayer.mod.audio.FakeLxPlatforms
import moe.ouom.neriplayer.mod.audio.ModAudio
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.mod.authoring.script.ScriptCompletionTest
import moe.ouom.neriplayer.mod.authoring.script.ScriptDesk
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.hook.reportFavorite
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.ModWords
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.ImageBlock
import moe.ouom.neriplayer.mod.page.PageOutline
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.ui.ShaderUniforms
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 文档里由几个文件组成的示例：每个文件夹打成包，原样装上跑一遍 */
class ModExamplesPackageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager
    private val song = SongItem(186016, "晴天", "周杰伦", "Netease叶惠美", 18905, 269_000, null)

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private fun assertNoErrors(modId: String) =
        assertEquals("", manager.logs.of(modId).filter { it.level == 'e' || it.level == 'w' }.joinToString("\n") { it.message })

    private suspend fun install(name: String, change: (ModPackage) -> ModPackage = { it }): InstalledMod =
        harness.install(change(packed(name))).also {
            assertNull("$name: ${it.haltMessage}", it.halt)
            assertNoErrors(it.id)
        }

    @Test
    fun everyFolderIsACleanPackage() = runBlocking {
        assertTrue("examples are missing in $examples", folders.size >= 4)
        val desk = ScriptDesk(ScriptCompletionTest.api, chinese = true, language = "zh")
        for (example in folders) {
            val name = example.name
            val code = packed(name)
            assertEquals("$name is read back the same", code.sha256, ModPackage.read(code.toBytes()).sha256)
            assertEquals(name, emptyList<String>(), desk.review(ScriptProject.of(code)).map { "${it.file}:${it.line} ${it.kind} ${it.detail}" })
            assertTrue("$name explains its files", "README.md" in code.sizes)
            val readme = checkNotNull(code.text("README.md"))
            for (path in code.sizes.keys - "README.md") assertTrue("$name does not explain $path", "`$path`" in readme || "`${path.substringBefore('/')}/`" in readme)
            val texts = code.sizes.keys.filter(ModWords::isWords).associateWith { ModWords.parse(it, checkNotNull(code.text(it))) }
            for ((path, words) in texts) assertEquals("$name $path", texts.getValue("i18n/zh.json").keys, words.keys)
            for (language in listOf("zh", "en")) {
                harness.language = language
                val mod = install(name)
                assertFalse(mod.manifest.name, '%' in mod.manifest.name + mod.manifest.description + mod.manifest.settings)
                for (setting in mod.manifest.settings) assertTrue(setting.key, setting.options.isEmpty() || setting.options.any { it.value == setting.default?.contentOrNull })
            }
        }
        val single = checkNotNull(examples.listFiles()).filter { it.extension == "js" }.map { ModManifestParser.parse(it.readText()).id }
        val ids = single + folders.map { ModManifestParser.parse(packed(it.name).script).id }
        assertEquals("every example needs its own id", ids.size, ids.toSet().size)
        for (document in listOf("README.md", "README_EN.md", "packages.md", "packages_EN.md")) {
            val text = File(documentation, document).readText()
            for (example in folders) assertTrue("${example.name} is missing in $document", "/mod/examples/${example.name})" in text)
        }
    }

    @Test
    fun theShelvesAreSearchedBrowsedAndPlayed() = runBlocking {
        val asked = ArrayList<RecordedRequest>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    synchronized(asked) { asked += request }
                    val query = request.url.queryParameter("q").orEmpty()
                    return when (request.url.encodedPath) {
                        "/advancedsearch.php" -> if ("etree" in query) MockResponse(code = 500) else MockResponse(
                            body = """{"response":{"numFound":31,"start":0,"docs":[{"identifier":"item-1","title":["First","x"],"creator":"C"}]}}"""
                        )
                        "/metadata/item-1" -> MockResponse(
                            body = """{"metadata":{"title":"Album","creator":"C"},"files":[{"name":"d1/01 Song #1.flac","title":"Song 1","length":"61.5"},
                                {"name":"d1/01 Song #1.mp3","length":"01:02"},{"name":"d1/02.ogg"},{"name":"cover.jpg"}]}"""
                        )
                        else -> MockResponse(code = 404)
                    }
                }
            }
            server.start()
            val host = "localhost:${server.port}"
            val platforms = FakeLxPlatforms()
            val catalog = ModCatalog(manager, platforms)
            val audio = ModAudio(manager, platforms, ModMedia(), harness.clock::get)
            // 正式的模组访问公网，测试里换成本机，所以要多给一项局域网权限
            val mod = install("archive-shelves") { code ->
                code.with("lib/archive.js", checkNotNull(code.text("lib/archive.js")).replace("https://archive.org", "http://$host"))
                    .with(PackPaths.ENTRY, code.script.replace("@permission network archive.org", "@permission network.lan\n * @permission network $host"))
            }
            assertEquals("a shelf that fails does not take the others with it", listOf("网络厂牌", "78 转老唱片", "有声书"), catalog.explore(mod.id).sections.map { it.title })
            val album = catalog.explore(mod.id).sections.first().playlists.single()
            val songs = catalog.playlistSongs(album, 1).songs
            assertEquals(listOf("Song 1", "02"), songs.map { it.name })
            assertEquals(listOf(61_500L, 0L), songs.map { it.durationMs })
            val before = asked.size
            assertEquals("http://$host/download/item-1/d1/01%20Song%20%231.mp3", plain(audio.resolve(songs.first(), "standard").url))
            assertEquals("audio/flac", audio.resolve(songs.first(), "lossless").mimeType)
            assertEquals("the item is fetched once", before, asked.size)

            manager.setSetting(mod.id, "shelf", JsonPrimitive("georgeblood"))
            val page = catalog.search(mod.id, "a:b) OR (c", 1)
            assertTrue(page.hasMore)
            assertEquals("collection:georgeblood AND mediatype:audio AND (a b OR c)", asked.last().url.queryParameter("q")?.replace(Regex(" +"), " "))
            assertTrue(plain(audio.resolve(page.songs.single(), "exhigh").url).orEmpty().endsWith(".mp3"))
            assertTrue("only punctuation is no search", catalog.search(mod.id, "()", 1).songs.isEmpty())
        }
    }

    @Test
    fun theMoodAlbumShowsItsPicturesAndKeepsSongs() = runBlocking {
        val mod = install("mood-diary")
        val overview = manager.pages.open(mod.id, ModPageTarget("moods")).also { it.load() }
        val cards = overview.state.value.blocks.filterIsInstance<CoversBlock>().single().items
        assertEquals(listOf("晴朗", "平静", "雨天", "深夜"), cards.map { it.title })
        assertTrue("every picture comes out of the package", cards.all { it.cover.orEmpty().startsWith("https://mod-files.invalid/") })

        val mood = manager.pages.open(mod.id, checkNotNull(cards[2].action?.open)).also { it.load() }
        assertEquals("雨天", mood.state.value.title)
        assertTrue(mood.state.value.blocks.filterIsInstance<ImageBlock>().single().url.orEmpty().endsWith("/assets/rain.webp"))
        val keep = checkNotNull(PageOutline.find(mood.state.value, "放进《${harness.services.song.name}》")) { mood.state.value.toString() }
        mood.press(checkNotNull(keep.action.run), keep.value)
        assertEquals(listOf(harness.services.song.name), mood.state.value.blocks.filterIsInstance<SongsBlock>().single().items.map(SongItem::name))
        overview.load()
        assertEquals("1 首", overview.state.value.blocks.filterIsInstance<CoversBlock>().single().items[2].detail)
        listOf(overview, mood).forEach { it.close() }
        assertNoErrors(mod.id)
    }

    @Test
    fun theWavesTakeTheirColorsFromTheData() = runBlocking {
        val mod = install("wave-background")
        fun background() = manager.appearance.value.background?.background
        harness.waitFor("the first background") { background() != null }
        val first = checkNotNull(background())
        assertTrue("half4 main" in first.shader.orEmpty())
        val uniforms = checkNotNull(first.uniforms)
        assertEquals("everything handed over is declared in the shader", uniforms.keys, ShaderUniforms(first.shader.orEmpty()).values(uniforms).keys)
        manager.setSetting(mod.id, "palette", JsonPrimitive("dusk"))
        harness.waitFor("the other colors") { background()?.uniforms?.get("sky") == JsonPrimitive("#F2A07B") }
        assertNoErrors(mod.id)
    }

    @Test
    fun theSharedWordsFollowTheLanguage() = runBlocking {
        val said = LinkedHashMap<String, String>()
        for (language in listOf("zh-Hant-TW", "en", "ja", "es", "fr")) {
            harness.language = language
            val mod = install("share-words")
            manager.setSetting(mod.id, "style", JsonPrimitive("warm"))
            harness.waitFor("the setting") { runBlocking { manager.settings(mod.id) }["style"] == JsonPrimitive("warm") }
            said[language] = ModPlayback(manager).sharedText(song, "before", null)
        }
        assertEquals(listOf("你一定要听听周杰伦 的《晴天》", "You have to hear “晴天” by 周杰伦"), listOf(said["zh-Hant-TW"], said["en"]))
        assertEquals("a language without texts uses English", said["en"], said["fr"])
        assertEquals("four different sentences", 4, said.values.toSet().size)

        val mod = checkNotNull(manager.mods.value.single())
        manager.setSetting(mod.id, "style", JsonPrimitive("time"))
        val shared = ModPlayback(manager).sharedText(song.copy(artist = ""), "before", "https://example.com/1")
        assertTrue(shared, "“晴天”" in shared && shared.endsWith("\nhttps://example.com/1") && "{" !in shared && "words." !in shared)
        assertNoErrors(mod.id)
    }

    @Test
    fun aNewFavoriteRings() = runBlocking {
        val mod = install("favorite-chime")
        ModPermission.entries.filter { it in mod.manifest.requestedPermissions }.forEach { manager.setGranted(mod.id, it, true) }
        fun heard() = harness.services.calls.filter { it.startsWith("sound:") }
        manager.runMenuItem(mod.id, "try", song)
        harness.waitFor("the bell") { heard().size == 1 }
        manager.setSetting(mod.id, "sound", JsonPrimitive("drop"))
        manager.setSetting(mod.id, "volume", JsonPrimitive(0.2))
        for (favorite in listOf(false, true)) manager.reportFavorite(song, favorite)
        harness.waitFor("the drop") { heard().size == 2 }
        assertEquals(listOf("bell" to 0.6f, "drop" to 0.2f).map { (name, volume) -> "sound:${File(examples, "favorite-chime/assets/$name.ogg").length()}@$volume" }, heard())
        assertNoErrors(mod.id)
    }

    private companion object {
        val documentation = File(System.getProperty("neri.mod.docs"))
        val examples = File(System.getProperty("neri.mod.examples"))
        val folders = checkNotNull(examples.listFiles(File::isDirectory)).sortedBy(File::getName)

        fun packed(name: String): ModPackage {
            val root = File(examples, name)
            return ModPackage.of(root.walk().filter(File::isFile).associate { it.relativeTo(root).invariantSeparatorsPath to it.readBytes() })
        }
    }
}
