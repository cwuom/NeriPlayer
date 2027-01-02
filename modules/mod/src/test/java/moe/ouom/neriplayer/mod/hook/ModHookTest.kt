package moe.ouom.neriplayer.mod.hook

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.audio.ModSongs.text
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.broker.ModQueue
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModHookTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager
    private val playback get() = ModPlayback(manager)
    private val lists get() = ModLists(manager)
    private val song get() = harness.services.song

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.newFolder("mods"))
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private fun songs(vararg names: String): List<SongItem> =
        names.mapIndexed { index, name -> song.copy(id = 100L + index, name = name, artist = "A") }

    private fun install(body: String, vararg permissions: String, id: String = ID, header: List<String> = emptyList()) = runBlocking {
        val script = ModTestHarness.neri(body.trimIndent(), *(permissions.map { "permission $it" } + header).toTypedArray())
        harness.install(script.replace("@id ${ModTestHarness.ID}", "@id $id"))
    }

    private suspend fun stored(key: String): JsonElement? {
        harness.waitFor(key) { runBlocking { manager.storage(ID)[key] } != null }
        return manager.storage(ID)[key]
    }

    private fun JsonElement?.at(name: String): JsonElement? = (this as? JsonObject)?.get(name)

    @Test
    fun aSongIsOnlyRefusedByAClearNo() = runBlocking {
        assertTrue("nobody asked", playback.mayPlay(song))
        install(
            """
            const answers = { a: false, b: { allow: false }, c: undefined, d: true, e: { allow: true }, f: 0, g: 'false' }
            neri.hook('player.beforePlay', ({ song }) => { if (song.title === 'broken') throw new Error('no'); return answers[song.title] })
            neri.hook('download.before', ({ song }) => song.title !== 'a')
            """,
            "playback.modify", "downloads"
        )
        assertTrue(playback.asksBeforePlay && playback.asksBeforeDownload)
        val (a, b, c, d) = songs("a", "b", "c", "d")
        assertEquals(listOf(false, false, true, true), listOf(a, b, c, d).map { playback.mayPlay(it) })
        assertTrue(songs("e", "f", "g", "broken").all { playback.mayPlay(it) })
        assertEquals(listOf(false, true), listOf(a, b).map { playback.mayDownload(it) })
        assertTrue(harness.log(ID).contains("player.beforePlay refused: a"))
        val told = ArrayList<String>()
        val telling = ModPlayback(manager) { told += "${it.modName} ${it.hook.id} ${it.title}" }
        for (song in listOf(a, c)) { telling.mayPlay(song); telling.mayDownload(song) }
        val name = manager.find(ID)?.manifest?.name
        assertEquals("the user hears who refused which song", listOf("$name player.beforePlay a", "$name download.before a"), told)

        manager.setGranted(ID, ModPermission.PlaybackModify, false)
        assertFalse(playback.asksBeforePlay)
        assertTrue("without the permission nobody is asked", playback.mayPlay(a))
    }

    @Test
    fun theNextSongComesFromTheAppOrFromTheMod() = runBlocking {
        val (first, second, third) = songs("first", "second", "third")
        harness.services.queue = ModQueue(listOf(first, second, third), 0)
        assertNull(playback.next(first, second))
        install(
            """
            neri.hook('player.beforeNext', async ({ song, next }) => {
              const { items } = await neri.player.queue()
              if (song.title === 'first') return items[2]
              if (song.title === 'second') return { song: next }
              if (song.title === 'third') return { id: 'made-up', source: 'local', title: 'nothing like this' }
              return undefined
            })
            """,
            "playback.modify", "player.read"
        )
        assertSame(third, playback.next(first, second))
        assertSame(third, playback.next(second, third))
        assertNull("an unknown song is not played", playback.next(third, null))
        assertTrue(harness.log(ID).contains("unknown song"))
        assertNull(playback.next(song, null))
    }

    @Test
    fun aQueueCanBeRearrangedAndExtended() = runBlocking {
        val queue = songs("one", "two", "three")
        assertSame(queue, playback.arrange(queue, 1))
        install(
            """
            neri.hook('queue.transform', ({ songs, index }) => {
              const rest = songs.filter((_, at) => at !== index).reverse()
              return [songs[index], ...rest, { id: '42', source: 'netease', title: 'added' }]
            })
            """,
            "playback.modify"
        )
        assertEquals(listOf("two", "three", "one", "added"), playback.arrange(queue, 1).map(SongItem::name))
        install("neri.hook('queue.transform', () => 'nonsense')", "playback.modify")
        assertSame("a useless answer changes nothing", queue, playback.arrange(queue, 1))
    }

    @Test
    fun severalModsWorkOnTheResultOfEachOther() = runBlocking {
        install("neri.hook('queue.transform', ({ songs }) => songs.slice(1))", "playback.modify", id = "a.first")
        install("neri.hook('queue.transform', ({ songs, index }) => { console.log('index ' + index); return [...songs].reverse() })", "playback.modify", id = "b.second")
        assertEquals(listOf("three", "two"), playback.arrange(songs("one", "two", "three"), 1).map(SongItem::name))
        assertTrue(harness.log("b.second").contains("index 0"))
    }

    @Test
    fun theNextModStillFindsThePlayingSongTheFirstOneLeftOut() = runBlocking {
        install("neri.hook('queue.transform', ({ songs, index }) => songs.filter((_, at) => at !== index))", "playback.modify", id = "a.first")
        install(
            "neri.hook('queue.transform', ({ songs, index }) => [songs[index], ...songs.filter((song) => song.title > songs[index].title)])",
            "playback.modify", id = "b.second"
        )
        assertEquals(listOf("b", "c"), playback.arrange(songs("a", "b", "c"), 1).map(SongItem::name))
    }

    @Test
    fun anOwnSongFromAPlaylistIsNotTakenForAnotherOneWhenItComesBack() = runBlocking {
        install("neri.hook('queue.transform', ({ songs }) => songs)", "playback.modify")
        val own = ModSongRef(ID, "7").let { ref ->
            song.copy(id = ref.numericId, name = "own", album = "", mediaUri = ref.mediaUri, channelId = ModSongRef.CHANNEL, audioId = ref.audioId, addedAt = 5L)
        }
        assertEquals(listOf("own", "other"), playback.arrange(listOf(own) + songs("other"), 0).map(SongItem::name))
    }

    @Test
    fun detailsAreCorrectedButNeverTheUsersOwn() = runBlocking {
        assertSame(song, playback.details(song))
        install(
            """
            neri.hook('metadata.load', ({ song }) => ({ title: song.title.replace(/ \(official\)$/, ''), artist: 'Real Name', album: 'ignored' }))
            neri.hook('cover.load', ({ song }) => ({
              cloud: 'https://img.example.com/a.jpg', platform: 'https://p1.music.126.net/b.jpg', elsewhere: 'https://tracker.invalid/c.jpg',
              sneaky: { coverUrl: 'https://img.example.com/d.jpg', title: 'renamed' },
            })[song.title])
            """,
            "metadata.modify", "network img.example.com"
        )
        val (cloud, platform, elsewhere, sneaky) = songs("cloud (official)", "platform", "elsewhere", "sneaky").map { playback.details(it) }
        assertEquals(listOf("cloud", "Real Name"), listOf(cloud.name, cloud.artist))
        assertEquals("https://img.example.com/a.jpg", cloud.coverUrl?.substringBefore('#'))
        assertEquals("https://p1.music.126.net/b.jpg", platform.coverUrl)
        assertNull("only hosts the mod declared", elsewhere.coverUrl)
        assertEquals("sneaky", sneaky.name)
        assertEquals(song.album, cloud.album)
        val named = playback.details(song.copy(customName = "我的叫法", name = "x (official)"))
        assertEquals("我的叫法", named.customName)
    }

    @Test
    fun listsCanBeSortedFilteredAndRelabelled() = runBlocking {
        val shown = songs("b", "a", "ad")
        assertSame(shown, lists.playlist("local", "1", "Mine", shown))
        assertFalse(lists.changesPlaylists)
        install(
            """
            neri.hook('playlist.load', ({ source, id, title, items }) => source === 'local' && id === '1' && title === 'Mine'
              ? items.filter((song) => song.title !== 'ad').sort((x, y) => x.title.localeCompare(y.title)) : undefined)
            neri.hook('recommend.results', ({ section, type, items }) => {
              if (section === 'hidden') return []
              if (type === 'playlists') return { items: [...items].reverse() }
              return items.map((song) => ({ ...song, title: song.title.toUpperCase() }))
            })
            neri.hook('search.query', ({ source, query }) => source === 'netease' ? query.trim() + ' live' : '')
            """,
            "lists.modify", "search.modify"
        )
        assertTrue(lists.changesPlaylists && lists.changesRecommendations)
        val sorted = lists.playlist("local", "1", "Mine", shown)
        assertEquals(listOf("a", "b"), sorted.map(SongItem::name))
        assertSame("untouched songs stay the same object", shown[1], sorted[0])
        assertSame(shown, lists.playlist("local", "2", "Other", shown))
        assertEquals(listOf("B", "A", "AD"), lists.recommendedSongs("netease", "trending", shown).map(SongItem::name))
        assertEquals(emptyList<SongItem>(), lists.recommendedSongs("netease", "hidden", shown))
        val cards = listOf(1, 2, 3)
        assertEquals(cards.reversed(), lists.recommendedCards("netease", "radar", cards) { ModCard("$it", "title $it") })
        assertEquals("hello live", lists.query("netease", " hello "))
        assertEquals("an empty answer keeps the words", "hello", lists.query("youtube", "hello"))
    }

    @Test
    fun songsWithTheSameNumberAreToldApartByTheirSource() = runBlocking {
        val netease = song.copy(id = 5, name = "netease")
        val youtube = song.copy(id = 6, name = "youtube", channelId = "youtubeMusic", audioId = "5")
        assertEquals(listOf("netease" to "5", "youtube" to "5"), listOf(netease, youtube).map { ModSongs.describe(it) }.map { it.text("source") to it.text("id") })
        val shown = listOf(netease, youtube, netease)
        install(
            """
            neri.hook('playlist.load', ({ id, items }) => {
              if (id === 'bare') return items.map(({ id }) => ({ id }))
              if (id === 'wrong') return items.map(({ id }) => ({ id, source: 'bilibili' }))
              return [...items].reverse()
            })
            """,
            "lists.modify"
        )
        assertEquals("the same song twice stays twice", shown.reversed(), lists.playlist("local", "1", "Mine", shown))
        assertEquals("nobody can tell which one is meant", emptyList<SongItem>(), lists.playlist("local", "bare", "Mine", shown.take(2)))
        assertEquals(emptyList<SongItem>(), lists.playlist("local", "wrong", "Mine", shown))
        assertEquals("one source needs no name", listOf(netease, netease), lists.playlist("local", "bare", "Mine", listOf(netease, netease)))
    }

    @Test
    fun namesFromAModAreOnlyShown() = runBlocking {
        install("neri.hook('playlist.load', ({ items }) => items.map((song) => ({ ...song, title: 'shown ' + song.title })))", "lists.modify")
        val original = song.copy(id = 70_001, name = "real")
        val shown = lists.playlist("netease", "1", "Mine", listOf(original)).single()
        assertEquals("shown real", shown.name)
        assertEquals("what gets saved is the original", original, SongLabels.original(shown))
    }

    @Test
    fun anAnswerThatComesAfterThePermissionWasTakenAwayDoesNotCount() = runBlocking {
        install(
            """
            const wait = (key) => new Promise((resolve) => {
              const look = async () => await neri.storage.get(key) ? resolve() : setTimeout(look, 5)
              look()
            })
            const later = async (answer) => { await neri.storage.set('asked', true); await wait('go'); return answer }
            neri.hook('player.beforePlay', () => later(false))
            neri.hook('playlist.load', () => later([]))
            """,
            "playback.modify", "lists.modify", "storage"
        )
        for ((permission, ask) in listOf<Pair<ModPermission, suspend () -> Boolean>>(
            ModPermission.PlaybackModify to { playback.mayPlay(song) },
            ModPermission.ListsModify to { lists.playlist("local", "1", "Mine", listOf(song)) == listOf(song) }
        )) {
            manager.changeStorage(ID) { JsonObject(emptyMap()) }
            val kept = async(Dispatchers.Default) { ask() }
            stored("asked")
            manager.setGranted(ID, permission, false)
            manager.changeStorage(ID) { JsonObject(it + ("go" to JsonPrimitive(true))) }
            assertTrue(permission.id, withTimeout(10_000) { kept.await() })
        }
    }

    @Test
    fun whatAModChangedIsDroppedWhenItsPermissionIsTakenAwayBeforeTheEnd() = runBlocking {
        install("neri.hook('queue.transform', () => [])\nneri.hook('player.beforeNext', () => 'a')", "playback.modify")
        install("neri.hook('queue.transform', () => [])", "playback.modify", id = "b.other")
        suspend fun allow(allowed: Boolean) = manager.setGranted(ID, ModPermission.PlaybackModify, allowed)
        suspend fun arrange(takenBackBy: String?) = manager.hooks.fold(ModHook.ArrangeQueue, "", 5_000, ::JsonPrimitive) { id, current, _ ->
            if (id == takenBackBy) allow(false)
            current + id
        }
        assertEquals(ID + "b.other", arrange(takenBackBy = null))
        assertEquals("while the answer was still being read", "", arrange(takenBackBy = ID))
        allow(true)
        assertEquals("while another mod was thinking", "", arrange(takenBackBy = "b.other"))
        assertEquals("b.other", arrange(takenBackBy = null))

        allow(true)
        suspend fun next(takenBack: Boolean) = manager.hooks.firstAnswer(ModHook.BeforeNext, JsonPrimitive(1), 5_000) { _, _ ->
            if (takenBack) allow(false)
            "chosen"
        }
        assertEquals("chosen", next(takenBack = false))
        assertNull(next(takenBack = true))
    }

    @Test
    fun aListIsNotAWayToChangeCovers() = runBlocking {
        install("neri.hook('playlist.load', ({ items }) => items.map((song) => ({ ...song, title: 'new', coverUrl: 'https://p1.music.126.net/b.jpg' })))", "lists.modify")
        val shown = lists.playlist("netease", "1", "List", listOf(song)).single()
        assertEquals("new" to song.coverUrl, shown.name to shown.coverUrl)
    }

    @Test
    fun theModsThatAnswerChangeWithTheirSettingsAndPermissions() = runBlocking {
        fun answering() = manager.answering(ModHook.LoadPlaylist, ModHook.SearchQuery)
        assertEquals(emptyList<Any>(), answering())
        install(
            """
            neri.hook('playlist.load', () => undefined)
            neri.settings.onClick('more', () => neri.hook('search.query', () => undefined))
            """,
            "lists.modify", "search.modify",
            header = listOf("""setting {"key":"on","type":"switch","title":"On"}""", """setting {"key":"more","type":"button","title":"More"}""")
        )
        install("neri.hook('download.before', () => undefined)", "downloads", id = "b.other")
        val before = answering()
        assertEquals(listOf(ID), before.map { it.id })
        assertEquals("nothing changed", before, answering())
        manager.setSetting(ID, "on", JsonPrimitive(true))
        val changed = answering()
        assertNotEquals("the old answers may be wrong now", before, changed)
        assertEquals(listOf(ID), changed.map { it.id })
        manager.pressSetting(ID, "more")
        harness.waitFor("another hook") { answering() != changed }
        assertEquals(listOf(ModHook.LoadPlaylist, ModHook.SearchQuery), answering().single().hooks)
        manager.setGranted(ID, ModPermission.ListsModify, false)
        manager.setGranted(ID, ModPermission.SearchModify, false)
        assertEquals(emptyList<Any>(), answering())
    }

    @Test
    fun bigPlaylistsAreNotCutOff() = runBlocking {
        install("neri.hook('playlist.load', ({ items }) => items.reverse())", "lists.modify")
        val many = List(3_000) { song.copy(id = it + 1L, name = "song $it") }
        assertEquals(many.reversed(), lists.playlist("local", "1", "Many", many))
    }

    @Test
    fun wordsAreCountedInTheScriptAndLinesArriveOnce() = runBlocking {
        install(
            """
            const lines = [], words = []
            neri.on('lyrics.line', async ({ text, index, translation }) => { lines.push([index, text, translation]); await neri.storage.set('lines', lines) })
            neri.on('lyrics.word', async ({ text, index, line }) => { words.push(text + index + line.length); await neri.storage.set('words' + words.length, words) })
            """,
            "player.read", "storage"
        )
        // 每个字都留出几十秒，机器再慢也不会因为送到时已经唱完而漏掉
        val line = SungLine(3, "Hello world", "你好", 1_000, 200_000, listOf(SungWord("Hello ", 1_000, 61_000), SungWord("world", 1_050, 200_000)))
        fun report(playing: Boolean, position: Long) =
            manager.reportLine(song, line, playing, position, 2f, System.currentTimeMillis())
        report(playing = false, position = 1_000)
        assertEquals("[[3,\"Hello world\",\"你好\"]]", stored("lines").toString())
        report(playing = true, position = 1_000)
        assertEquals("[\"Hello 011\",\"world111\"]", stored("words2").toString())
        report(playing = true, position = 61_500)
        assertEquals("a word that is over is not repeated", "[\"Hello 011\",\"world111\",\"world111\"]", stored("words3").toString())
        assertEquals("the line itself was announced once", 1, (stored("lines") as List<*>).size)
    }

    @Test
    fun theOtherEventsCarryWhatTheyPromise() = runBlocking {
        install(
            """
            for (const name of ['player.completed', 'queue.changed', 'audio.analysis', 'library.changed', 'download.finished']) {
              neri.on(name, (value) => neri.storage.set(name, value))
            }
            """,
            "player.read", "library.read", "downloads", "storage"
        )
        manager.reportCompleted(song)
        manager.reportQueue(12, 3)
        manager.reportLibrary()
        playback.downloaded(song)
        manager.reportAnalysis(
            song, SongAnalysis(98, listOf(ClimaxSpan(60_000, 90_000)), listOf(MoodPart("bright", 0.6f, 0.7f, 0.8f)), listOf("pop"))
        )
        assertEquals(JsonPrimitive(269_000), stored("player.completed").at("durationMs"))
        assertEquals("""{"size":12,"index":3}""", stored("queue.changed").toString())
        assertEquals("{}", stored("library.changed").toString())
        assertEquals(JsonPrimitive("晴天"), stored("download.finished").at("song").at("title"))
        val analysis = stored("audio.analysis")
        assertEquals(JsonPrimitive(98), analysis.at("bpm"))
        assertEquals("""[{"name":"bright","share":0.6,"energy":0.7,"brightness":0.8}]""", analysis.at("moods").toString())
    }

    /** 界面重建、模组重载都不算启动，只有换了进程才说，而且等真的用起来了才说 */
    @Test
    fun aStartIsToldOnceTheAppIsInUseAndOnlyToModsThatWereThere() = runBlocking {
        val script = """
            neri.on('app.started', ({ startedAt }) => console.log('started ' + startedAt + ' ' + (startedAt === neri.app.startedAt)))
            """
        install(script, "device.state")
        harness.waitFor("the index on disk") { folder.root.resolve("mods/index.json").run { exists() && ID in readText() } }
        harness.clock.set(2_000_000L)
        val restarted = harness.create(load = false)
        harness.clock.set(3_000_000L)
        val visible = CompletableDeferred<Unit>()
        val told = async { restarted.reportStart { visible.await() } }
        restarted.load()
        restarted.awaitLoaded()
        fun log() = restarted.logs.of(ID).joinToString("\n") { it.message }
        assertFalse(told.isCompleted)
        assertFalse(log(), "started" in log())
        visible.complete(Unit)
        told.await()
        harness.waitFor("the start") { "started 2000000 true" in log() }
        restarted.setEnabled(ID, false)
        restarted.setEnabled(ID, true)
        restarted.report(ModSignal.Visible(true))
        assertEquals(1, Regex("started \\d+").findAll(log()).count())
    }

    /** 更新写好了、新脚本还没说自己听什么，应用就关了。下次打开时也要收到，而且只收到一次 */
    @Test
    fun aStartReachesAModThatHasYetToSayWhatItListensTo() = runBlocking {
        install("neri.on('app.started', () => console.log('started'))", "device.state")
        val index = folder.root.resolve("mods/index.json")
        harness.waitFor("the index on disk") { index.exists() && "app.started" in index.readText() }
        val records = Json.parseToJsonElement(index.readText()).jsonArray.map { JsonObject(it.jsonObject - "contributions" - "declaredBy") }
        index.writeText(JsonArray(records).toString())
        val restarted = harness.create(load = false)
        restarted.load()
        restarted.reportStart {}
        fun log() = restarted.logs.of(ID).joinToString("\n") { it.message }
        harness.waitFor("the start") { "started" in log() }
        restarted.report(ModSignal.Visible(true))
        assertEquals(log(), 1, Regex("started").findAll(log()).count())
    }

    /** 脚本会拿它和 `neri.app.startedAt` 比，试运行时两个也要一样 */
    @Test
    fun aTriedStartIsTheStartOfTheApp() = runBlocking {
        install("neri.on('app.started', ({ startedAt }) => console.log('same ' + (startedAt === neri.app.startedAt)))", "device.state")
        val trials = ModTrials(manager)
        val trial = trials.of(checkNotNull(manager.find(ID))).single()
        assertNull(trials.run(ID, trial, "", null).error)
        harness.waitFor("the event") { "same " in harness.log(ID) }
        assertTrue(harness.log(ID), "same true" in harness.log(ID))
    }

    @Test
    fun everyHookCanBeTriedAlone() = runBlocking {
        val events = ModHook.entries.filter { it.id in EVENTS }
        val hooks = ModHook.entries - events.toSet()
        install(
            hooks.joinToString("\n") { "neri.hook('${it.id}', (input) => { console.log('${it.id} ' + Object.keys(input)); return undefined })" } + "\n" +
                events.joinToString("\n") { "neri.on('${it.id}', (input) => console.log('${it.id} ' + Object.keys(input)))" },
            *ModHook.entries.map { it.permission.id }.distinct().toTypedArray()
        )
        val trials = ModTrials(manager)
        val mod = checkNotNull(manager.find(ID))
        assertEquals(ModHook.entries.size, trials.of(mod).size)
        for (trial in trials.of(mod)) assertNull(trial.key, trials.run(ID, trial, "words", null).error)
        for (hook in ModHook.entries) harness.waitFor(hook.id) { harness.log(ID).contains("${hook.id} ") }
        assertFalse(harness.log(ID), harness.log(ID).contains("undefined"))
    }

    private companion object {
        const val ID = "com.example.hooks"
        val EVENTS = setOf(
            "player.track", "player.state", "player.finished", "player.completed", "queue.changed", "lyrics.line", "lyrics.word",
            "audio.analysis", "library.changed", "library.favorite", "download.finished",
            "player.error", "player.seeked", "player.mode", "player.quality", "output.changed", "volume.changed", "timer.changed",
            "network.changed", "power.changed", "app.visible", "app.theme", "app.started"
        )
    }
}
