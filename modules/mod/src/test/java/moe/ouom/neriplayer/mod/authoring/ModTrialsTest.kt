package moe.ouom.neriplayer.mod.authoring

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModTrialsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() = HostEngine.require()

    private val script = ModTestHarness.neri(
        """
        neri.source({
          name: 'Test',
          search: (query) => [{ id: 'song-' + query, title: query }],
          url: (song, quality) => ({ url: 'https://example.com/' + song.id + '-' + quality }),
          playlists: () => [{ id: 'list-7', title: 'Seven' }],
          playlist: (id) => [{ id: id + '-song', title: id }],
          explore: () => { throw new Error('nothing to explore') },
          login: { fields: [], submit: () => ({ name: 'me' }) },
        })
        neri.menu({ id: 'greet', title: 'Greet', onClick: (song) => 'hello ' + song.title })
        neri.hook('lyrics.load', ({ lyric }) => lyric.toUpperCase())
        neri.hook('search.results', ({ query, items }) => items.map((item) => ({ ...item, title: query })))
        neri.hook('playback.resolve', ({ reason }) => { console.log(reason) })
        neri.on('player.track', ({ song }) => console.log('now ' + song.title))
        """.trimIndent(),
        *listOf("source", "account", "ui.menu", "lyrics.modify", "search.modify", "playback.modify", "player.read").map { "permission $it" }.toTypedArray()
    )

    @Test
    fun eachPartRunsOnItsOwn() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(script)
            val trials = ModTrials(harness.manager)
            assertEquals(
                harness.log(mod.id),
                listOf("source.search", "source.url", "source.explore", "source.playlists", "source.playlist", "menu.greet") +
                    listOf("lyrics.load", "search.results", "playback.resolve", "player.track"),
                trials.of(mod).map(ModTrial::key)
            )
            assertNull("signing in belongs to the form of the app", trials.find(mod, "source.login"))
            suspend fun run(key: String, text: String = ""): ModTrialResult = trials.run(mod.id, checkNotNull(trials.find(mod, key)), text, playing = null)

            assertTrue(run("source.url").value.toString(), "/1-high" in run("source.url").value.toString())
            assertTrue(run("source.search", "abc").value.toString().contains("song-abc"))
            assertTrue("the song just found is used", "song-abc-high" in run("source.url").value.toString())
            run("source.playlists")
            assertTrue("list-7-song" in run("source.playlist").value.toString())
            assertEquals("\"hello Sample\"", run("menu.greet").value.toString())
            assertEquals("\"[00:01.00]A\"", run("lyrics.load", "[00:01.00]a").value.toString())
            assertTrue("found" in run("search.results", "found").value.toString())
            assertNull(run("playback.resolve").error)
            run("player.track")
            harness.waitFor("the event") { "now Sample" in harness.log(mod.id) }

            val failed = run("source.explore")
            assertNull(failed.value)
            assertTrue(failed.error.orEmpty(), "nothing to explore" in failed.error.orEmpty())
            assertEquals("the line is known", 19, failed.line)
        }
    }

    @Test
    fun browsingUsesWhatTheLastAnswerShowed() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(
                ModTestHarness.neri(
                    """
                    neri.source({
                      name: 'Test',
                      search: () => [{ id: 's', title: 'S', artists: [{ id: 'art', name: 'A' }], album: { id: 'alb', title: 'T' } }],
                      suggest: (text) => [text + '!'],
                      explore: () => [{ id: 'sec', title: 'Section' }],
                      exploreMore: (section, page) => [{ id: section + page, title: 'x' }],
                      home: () => [],
                      album: (id, page) => [{ id: id + page, title: 'x' }],
                      artist: (id) => ({ name: id }),
                      artistItems: (id, tab, page) => [{ id: id + tab + page, title: 'x' }],
                    })
                    """.trimIndent(), "permission source"
                )
            )
            val trials = ModTrials(harness.manager)
            assertEquals(
                listOf("search", "suggest", "home", "explore", "exploreMore", "album", "artist", "artistItems"), trials.of(mod).map(ModTrial::label)
            )
            assertTrue(checkNotNull(trials.find(mod, "source.suggest")).takesText)
            suspend fun run(method: String, text: String = "") =
                trials.run(mod.id, checkNotNull(trials.find(mod, "source.$method")), text, playing = null).value.toString()

            assertTrue("typed" in run("album", "typed"))
            assertTrue("a!" in run("suggest", "a"))
            run("search")
            run("explore")
            assertTrue("alb1" in run("album"))
            assertTrue("art" in run("artist"))
            assertTrue("artsongs1" in run("artistItems"))
            assertTrue("sec1" in run("exploreMore"))
            assertEquals("[]", run("home"))
        }
    }

    @Test
    fun buttonsAndTheEndOfASongCanBeTried() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(
                ModTestHarness.neri(
                    """
                    neri.settings.onClick('clear', () => console.log('cleared'))
                    neri.on('player.finished', ({ song, playedMs, completed }) => console.log([song.title, playedMs > 0, completed].join()))
                    """.trimIndent(),
                    """setting {"key":"clear","type":"button","title":"清空"}""", "permission player.read"
                )
            )
            val trials = ModTrials(harness.manager)
            assertEquals(listOf("button.clear" to "清空", "player.finished" to "player.finished"), trials.of(mod).map { it.key to it.label })
            for (trial in trials.of(mod)) assertNull(trials.run(mod.id, trial, "", playing = null).error)
            harness.waitFor("both") { "cleared" in harness.log(mod.id) && "Sample,true,true" in harness.log(mod.id) }
        }
    }

    @Test
    fun aRouteAnswersWithoutAPort() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(
                ModTestHarness.neri(
                    """
                    neri.server.listen({
                      port: 8790,
                      routes: {
                        'GET /songs/:id/:part': ({ params, query, path }) => ({ json: { params, query, path } }),
                        'POST /echo': (request) => ({ json: request.json() }),
                        'GET /broken': () => { throw new Error('nothing here') },
                      },
                    })
                    """.trimIndent(),
                    "permission server"
                )
            )
            val trials = ModTrials(harness.manager)
            assertEquals(
                mapOf("server.GET /songs/:id/:part" to true, "server.POST /echo" to true, "server.GET /broken" to false),
                trials.of(mod).associate { it.key to it.takesText }
            )
            suspend fun run(key: String, text: String = "", given: String = "{}"): ModTrialResult =
                trials.run(mod.id, checkNotNull(trials.find(mod, key)), text, playing = null, given = Json.parseToJsonElement(given).jsonObject)

            val found = run("server.GET /songs/:id/:part", "7", """{"query":"limit=5"}""").value.toString()
            for (part in listOf("/songs/7/1", "limit", "5")) assertTrue(found, part in found)
            assertTrue("hello" in run("server.POST /echo", """{"say":"hello"}""").value.toString())
            val broken = run("server.GET /broken")
            assertTrue(broken.error.orEmpty(), "nothing here" in broken.error.orEmpty())
            assertEquals(12, broken.line)
            assertTrue("no port was opened", harness.manager.servers.states.value.isEmpty())
        }
    }

    @Test
    fun tryingALyricEventWaitsForTheListenerEveryTime() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(
                ModTestHarness.neri(
                    """
                    const heard = []
                    const later = () => new Promise((resolve) => setTimeout(resolve, 30))
                    for (const name of ['lyrics.line', 'lyrics.word']) neri.on(name, async ({ text }) => {
                      await later()
                      heard.push(text)
                      await neri.storage.set('heard', heard)
                    })
                    """.trimIndent(),
                    "permission player.read", "permission storage"
                )
            )
            val trials = ModTrials(harness.manager)
            for (key in listOf("lyrics.line", "lyrics.line", "lyrics.word")) {
                assertNull(trials.run(mod.id, checkNotNull(trials.find(mod, key)), "", playing = null).error)
            }
            assertEquals(
                "everything is done by the time the result is shown",
                """["Hello world","Hello world","Hello ","world"]""", harness.manager.storage(mod.id)["heard"].toString()
            )
        }
    }

    /** 会改动账号的不能在这里试，只读的对着刚搜到的歌来试 */
    @Test
    fun onlyTheReadingPartsOfAnAccountCanBeTried() = runBlocking {
        val writing = listOf("create", "add", "remove", "rename", "delete", "like", "save", "comment", "likeComment", "played")
        val source = """neri.source({
            name: 'Full', search: (query) => [{ id: `found-${'$'}{query}`, title: query }],
            ${writing.joinToString { "$it: () => { throw new Error('$it was called') }" }},
            liked: (songs) => songs.map((song) => song.id), savedAlbums: (page) => [{ id: 1, title: `page ${'$'}{page}` }],
            similar: (song) => [{ id: `like-${'$'}{song.id}`, title: 'S' }], radio: ({ song, recent }) => [{ id: `${'$'}{song.id}-${'$'}{recent.length}`, title: 'R' }],
            comments: (target, { page, sort, parent }) => [{ id: 1, author: 'A', text: [target.type, target.id, page, sort, parent].join() }],
            link: (target) => `https://example.com/${'$'}{target.id}`, open: (url) => ({ song: { id: url, title: 'O' } }),
        })"""
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(ModTestHarness.neri(source, "permission source"))
            val trials = ModTrials(harness.manager)
            assertEquals(
                listOf("search", "savedAlbums", "liked", "similar", "radio", "comments", "link", "open").map { "source.$it" },
                trials.of(mod).map(ModTrial::key)
            )
            suspend fun run(key: String, text: String = ""): String =
                trials.run(mod.id, trials.find(mod, "source.$key")!!, text, playing = null).let { it.error ?: it.value.toString() }
            run("search", "7")
            for ((key, expected) in listOf(
                "savedAlbums" to "page 1", "liked" to "found-7", "similar" to "like-found-7", "radio" to "found-7-0",
                "comments" to "song,found-7,1,hot,", "link" to "https://example.com/found-7"
            )) assertTrue("$key: ${run(key)}", expected in run(key))
            assertTrue(trials.find(mod, "source.open")!!.takesText)
            assertTrue("https://example.com/song/1" in run("open", "https://example.com/song/1"))
        }
    }

    @Test
    fun aMissingPermissionIsReported() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(script, grants = emptySet())
            val trials = ModTrials(harness.manager)
            for (key in listOf("menu.greet", "player.track")) {
                val result = trials.run(mod.id, trials.of(mod).first { it.key == key }, "", null)
                assertTrue(result.error.orEmpty(), "not granted" in result.error.orEmpty())
            }
        }
    }
}
