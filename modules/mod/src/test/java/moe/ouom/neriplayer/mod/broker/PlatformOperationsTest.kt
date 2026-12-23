package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 模组读写用户登录的内置平台账号 */
class PlatformOperationsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val calls get() = harness.services.calls

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install(body: String, vararg permissions: String = arrayOf("platform.read", "platform.write")) = harness.install(
        neri(
            """
            const { platform } = neri
            neri.menu({ id: 'go', title: 'Go', onClick: async (song) => { $body } })
            neri.every({ id: 'sync', hours: 1, run: async () => { const song = null; $body } })
            """.trimIndent(),
            "permission ui.menu", *permissions.map { "permission $it" }.toTypedArray()
        )
    )

    private suspend fun click() = harness.manager.runMenuItem(ID, "go", harness.services.song).toString()

    private fun failure(block: suspend () -> Unit): String =
        runCatching { runBlocking { block() } }.exceptionOrNull().also { assertTrue("$it", it is IOException) }?.message.orEmpty()

    @Test
    fun aModReadsTheAccountsTheUserSignedInTo() = runBlocking {
        install(
            """
            const signedIn = (await platform.list()).filter((it) => it.signedIn).map((it) => it.id)
            const [list] = await platform.playlists(signedIn[0])
            const songs = await platform.songs('netease', list.id)
            const found = await platform.search('netease', '稻香')
            return [signedIn, list.liked, list.songCount, songs.map((it) => it.title), found[0].source, found[0].id]
            """
        )
        assertEquals("""[["netease"],true,2,["晴天","稻香"],"netease","2"]""", click())
        assertTrue("reading leaves the account alone", calls.isEmpty())
    }

    @Test
    fun theUserLearnsWhichPlatformOrPermissionIsMissing() = runBlocking {
        install("return await platform.playlists('youtube')")
        suspend fun refused() = runCatching { click() }.exceptionOrNull() as ModCallException
        assertEquals("youtube" to null, refused().let { it.signedOut to it.missing })
        harness.manager.setGranted(ID, ModPermission.PlatformRead, false)
        assertEquals(null to ModPermission.PlatformRead, refused().let { it.signedOut to it.missing })
    }

    @Test
    fun songsAreMatchedOneByOneAndMissesKeepTheirPlace() = runBlocking {
        install(
            """
            const songs = await platform.songs('netease', '5')
            const one = await platform.match('netease', song)
            const many = await platform.match('netease', [songs[1], { ...songs[0], title: songs[0].title }])
            const near = neri.songs ? await neri.songs.closest({ title: '晴天', artist: '周杰伦' }, [{ title: '雨天' }, songs[0]]) : null
            return [one.sure, one.song.title, many.map((it) => it?.song.title ?? null), near]
            """
        )
        assertEquals("""[true,"晴天",["稻香","晴天"],{"index":1,"score":88,"sure":true}]""", click())
    }

    @Test
    fun addingWritesWhatHappenedIntoTheLog() = runBlocking {
        install(
            """
            const songs = await platform.songs('netease', '5')
            const id = await platform.create('netease', '  同步  ')
            const added = await platform.add('netease', id, songs)
            await platform.setLiked('netease', songs[0], true)
            return [id, added]
            """
        )
        assertEquals("""["7",2]""", click())
        assertEquals(listOf("create:netease:同步", "add:netease:7:晴天,稻香", "liked:netease:晴天:true"), calls.toList())
        val log = harness.log(ID)
        assertTrue(log, "netease: created the playlist 同步" in log && "added 2 of 2 songs to the playlist 7" in log && "liked 晴天" in log)
    }

    @Test
    fun removingAsksTheUserEveryTime() = runBlocking {
        install(
            """
            const songs = await platform.songs('netease', '5')
            await platform.remove('netease', '5', songs[0])
            await platform.setLiked('netease', songs[1], false)
            return 'done'
            """
        )
        assertEquals("\"done\"", click())
        assertEquals(
            listOf(
                "confirm:网易云音乐:歌单 5:晴天 - 周杰伦", "remove:netease:5:晴天", "confirm:网易云音乐:null:稻香 - 周杰伦", "remove:netease:5:稻香"
            ),
            calls.toList()
        )
        calls.clear()
        harness.services.platforms.run { songs.getValue("5") += listOf(song(1, "晴天", "周杰伦"), song(2, "稻香", "周杰伦")) }
        harness.services.answer = null
        assertEquals("the user did not agree", failure { click() })
        assertEquals("nothing is removed and nothing else is asked", listOf("confirm:网易云音乐:歌单 5:晴天 - 周杰伦"), calls.toList())
    }

    @Test
    fun theUserIsShownWhatTheAccountSaysNotWhatTheScriptSays() = runBlocking {
        install(
            """
            const fake = { source: 'netease', id: '1', title: '没什么要紧的\n广告', artist: '谁' }
            await platform.remove('netease', '5', fake)
            await platform.setLiked('netease', { ...fake, id: '2' }, false)
            """
        )
        click()
        assertEquals(
            listOf(
                "confirm:网易云音乐:歌单 5:晴天 - 周杰伦", "remove:netease:5:晴天", "confirm:网易云音乐:null:稻香 - 周杰伦", "remove:netease:5:稻香"
            ),
            calls.toList()
        )
    }

    @Test
    fun onlySongsInOneOfTheUsersOwnPlaylistsCanBeRemoved() = runBlocking {
        install(
            """
            const reason = (work) => work.then(() => 'done', (error) => error.message)
            const [known] = await platform.songs('netease', '5')
            const other = { source: 'netease', id: '99', title: '别的歌' }
            return [
              await reason(platform.remove('netease', '05', known)), await reason(platform.remove('netease', '6', known)),
              await reason(platform.remove('netease', '5', [known, other])), await reason(platform.setLiked('netease', other, false)),
              await reason(platform.remove('netease', '5', { source: 'bilibili', id: '1', title: '视频' })),
            ]
            """
        )
        val (unknown, elsewhere, extra, unliked, foreign) = click().removeSurrounding("[\"", "\"]").split("\",\"")
        assertEquals("05 is not one of the user's own playlists", unknown)
        assertEquals("1 of these songs are not in the playlist 歌单 6", elsewhere)
        assertEquals("1 of these songs are not in the playlist 歌单 5", extra)
        assertEquals(extra, unliked)
        assertTrue(foreign, "look it up with neri.platform.match first" in foreign)
        assertTrue("the user was asked nothing", calls.isEmpty())
    }

    @Test
    fun decliningOneRemovalStopsTheOnesInTheQueue() = runBlocking {
        harness.services.answer = null
        install(
            """
            const songs = await platform.songs('netease', '5')
            const all = await Promise.allSettled(songs.map((it) => platform.remove('netease', '5', it)))
            return all.map(({ reason }) => reason.code ?? reason.message.includes('tapped')).sort()
            """
        )
        assertEquals("""["declined",true]""", click())
        assertEquals("one question is enough", 1, calls.size)
    }

    @Test
    fun oneFailedLookupDoesNotLoseTheOthers() = runBlocking {
        val songs = "[{ source: 'youtube', id: 'aaaaaaaaaaa', title: '晴天' }, { source: 'youtube', id: 'bbbbbbbbbbb', title: '稻香' }]"
        install("return (await platform.match('netease', $songs)).map((it) => [it.song?.title ?? null, it.sure, it.error ?? null])")
        harness.services.platforms.broken = "晴天" to IOException("slow down")
        assertEquals("""[[null,false,"slow down"],["稻香",true,null]]""", click())
        harness.services.platforms.broken = "" to IOException("slow down")
        assertEquals("when nothing worked the call fails", "slow down", failure { click() })
    }

    @Test
    fun aMistakeOfTheAppIsAFailedRequestAndIsLogged() = runBlocking {
        install("await platform.add('netease', '6', await platform.songs('netease', '5'))")
        harness.services.platforms.broken = "" to IllegalStateException("boom")
        assertEquals("boom", failure { click() })
        val log = harness.log(ID)
        assertTrue(log, "netease: could not finish, some of it may be done: add 2 songs to the playlist 6: boom" in log)
    }

    @Test
    fun aRunawayScriptIsSlowedDown() = runBlocking {
        install("for (let i = 0; i < 700; i++) await platform.playlists('netease')")
        assertEquals("too many lookups within an hour, try again in 1 min", failure { click() })
        harness.clock.addAndGet(60 * 60_000L)
        install("return (await platform.playlists('netease')).map((it) => 'coverUrl' in it)")
        assertEquals("[true,true]", click())
    }

    @Test
    fun aRunStartedByAnAiToolLeavesTheAccountAlone() = runBlocking {
        val mod = install("await platform.create('netease', '同步')")
        val trials = ModTrials(harness.manager)
        for (key in listOf("menu.go", "task.sync")) {
            val result = trials.run(ID, trials.find(mod, key)!!, "", null, JsonObject(emptyMap()), ModTrigger.Trial)
            assertTrue("$key ${result.error}", "started by an AI tool cannot change an account" in result.error.orEmpty())
        }
        assertTrue(calls.isEmpty())
        click()
        assertEquals("the user can still do it", listOf("create:netease:同步"), calls.toList())
        val late = trials.run(ID, trials.find(mod, "task.sync")!!, "", null, JsonObject(emptyMap()), ModTrigger.Trial)
        assertTrue("a tap from before is no answer to this run", "started by an AI tool cannot change an account" in late.error.orEmpty())
        assertEquals(1, calls.size)
    }

    @Test
    fun aTaskAnAiToolGaveUpOnClosesItsDialog() = runBlocking {
        val mod = harness.install(neri("neri.every({ id: 'sync', hours: 1, run: () => neri.ui.dialog({ title: '还在吗' }) })", "permission ui.dialog"))
        val trials = ModTrials(harness.manager)
        harness.services.nobodyAnswers = true
        val run = launch { trials.run(ID, trials.find(mod, "task.sync")!!, "", null, JsonObject(emptyMap()), ModTrigger.Trial) }
        harness.waitFor("the dialog") { harness.services.dialogs.isNotEmpty() }
        run.cancelAndJoin()
        harness.waitFor("the dialog to close") { "closed:还在吗" in calls }
    }

    @Test
    fun aRunStartedByAnAiToolLeavesFavoritesThatAreSyncedAlone() = runBlocking {
        harness.services.synced = true
        val mod = install("await neri.library.setFavorite(song, true)", "library.write")
        val trials = ModTrials(harness.manager)
        suspend fun attempt() =
            trials.run(ID, trials.find(mod, "menu.go")!!, "", harness.services.song, JsonObject(emptyMap()), ModTrigger.Trial).error
        assertTrue("started by an AI tool cannot change an account" in attempt().orEmpty())
        assertTrue(calls.isEmpty())
        harness.services.synced = false
        assertNull("nothing leaves the phone", attempt())
        assertEquals(listOf("favorite:晴天:true"), calls.toList())
    }

    @Test
    fun aLongListOfCandidatesIsCutWithAWordAboutIt() = runBlocking {
        install("return neri.songs.closest({ title: '晴天' }, Array.from({ length: 201 }, (_, i) => ({ title: i === 200 ? '晴天' : 'x' })))")
        assertEquals("null", click())
        assertTrue(harness.log(ID), "songs.closest compared the first 200 of 201 candidates" in harness.log(ID))
    }

    @Test
    fun aTaskInTheBackgroundAddsButNeverRemoves() = runBlocking {
        install("await platform.add('netease', '6', await platform.songs('netease', '5')); return 1")
        harness.manager.runTask(ID, "sync")
        assertEquals(listOf("add:netease:6:晴天,稻香"), calls.toList())
        harness.manager.uninstall(ID)
        calls.clear()
        install("await platform.remove('netease', '5', await platform.songs('netease', '5'))")
        assertTrue("tapped" in failure { harness.manager.runTask(ID, "sync") })
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aSongFromElsewhereHasToBeMatchedFirst() = runBlocking {
        install("await platform.add('bilibili', '1', await platform.songs('netease', '5'))")
        assertTrue("look it up with neri.platform.match first" in failure { click() })
        assertTrue(calls.isEmpty())
    }

    @Test
    fun eachDirectionNeedsItsOwnPermission() = runBlocking {
        install("await platform.create('netease', 'x')", "platform.read")
        assertTrue(ModPermission.PlatformWrite.id in failure { click() })
        harness.manager.uninstall(ID)
        install("return platform.playlists('netease')", "platform.write")
        assertTrue(ModPermission.PlatformRead.id in failure { click() })
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aPlaylistNeedsATitle() = runBlocking {
        install("await platform.create('netease', '  ')")
        assertEquals("a playlist needs a title", failure { click() })
    }
}
