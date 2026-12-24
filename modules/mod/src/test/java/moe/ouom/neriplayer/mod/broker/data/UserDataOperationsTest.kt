package moe.ouom.neriplayer.mod.broker.data

import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.authoring.ModTrial
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 收听记录、下载、收藏和平台内容，从脚本一直走到应用这一侧 */
class UserDataOperationsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val calls get() = harness.services.calls
    private val data get() = harness.services.data

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install(body: String, vararg permissions: String) = harness.install(
        neri(
            """
            const { history, downloads, library, platform } = neri
            neri.menu({ id: 'go', title: 'Go', onClick: async (song) => { $body } })
            neri.every({ id: 'task', hours: 1, run: async () => { const song = null; $body } })
            """.trimIndent(),
            "permission ui.menu", *permissions.map { "permission $it" }.toTypedArray()
        )
    )

    /** 上一个模组换成这一个，再点一次它的菜单 */
    private suspend fun run(body: String, vararg permissions: String): String {
        if (harness.manager.find(ID) != null) harness.manager.uninstall(ID)
        install(body, *permissions)
        return click()
    }

    private suspend fun click() = harness.manager.runMenuItem(ID, "go", harness.services.song).toString()

    private fun failure(block: suspend () -> Unit): String =
        runCatching { runBlocking { block() } }.exceptionOrNull().also { assertTrue("$it", it is IOException) }?.message.orEmpty()

    @Test
    fun historyComesInPagesAndCanBeCollected() = runBlocking {
        val answer = run(
            """
            const first = await history.records({ from: '2026-01-01', to: '2026-03-20', limit: 2 })
            const all = await neri.collect((after) => history.songs({ days: 7, limit: 2, after }))
            return [first.next, first.items.map((it) => [it.day, it.song.title, it.plays]), all.map((it) => it.song.id), all[0].firstAt, all[0].lastAt]
            """,
            "history.read"
        )
        assertEquals("""[2,[["2026-03-20","听过 0",9],["2026-03-19","听过 1",8]],["100","101","102","103","104"],null,2000]""", answer)
        val (records, songs) = data.queries
        assertEquals(LocalDate.of(2026, 1, 1) to LocalDate.of(2026, 3, 20), records.from to records.to)
        assertEquals("seven days including today", LocalDate.of(2026, 3, 14) to null, songs.from to songs.to)
        assertEquals("one more than asked tells whether there is another page", listOf(3, 3, 3, 3), data.queries.map { it.limit })
        assertEquals(listOf(0, 0, 2, 4), data.queries.map { it.after })
    }

    @Test
    fun historyIsAlsoAvailableAsNumbers() = runBlocking {
        val answer = run(
            """
            const { songs, plays, weekdays, hours, undated } = await history.summary()
            const [artist] = (await history.artists({ sort: 'time' })).items
            const [album] = (await history.albums()).items
            const [day] = (await history.days({ limit: 1 })).items
            const one = await history.of({ source: 'netease', id: '101', title: 'x' })
            const many = await history.of([song, { source: 'netease', id: '100', title: 'x' }])
            return [songs, plays, weekdays.length, hours.length, undated, artist.coverUrl, album.coverUrl, day.day, one.plays, many.map((it) => it?.plays ?? null)]
            """,
            "history.read"
        )
        assertEquals("""[5,15,7,24,true,null,"https://c/100.jpg","2026-03-20",8,[null,9]]""", answer)
        assertEquals(ModHistoryOrder.Time, data.queries[1].order)
    }

    @Test
    fun historySaysWhatIsWrongWithAQuestion() = runBlocking {
        for ((call, words) in mapOf(
            "history.songs({ sort: 'best' })" to "use one of plays, time, recent, first",
            "history.songs({ from: 'yesterday' })" to "from must look like",
            "history.songs({ from: '2026-02-02', to: '2026-02-01' })" to "from must not be later",
            "history.songs({ limit: 501 })" to "limit must be a whole number from 1 to 500",
            "history.of({ title: 'nobody knows' })" to "song",
            "neri.collect(async () => ({ items: [], next: 1 }))" to "the same page twice",
            "neri.collect(async () => [])" to "a page with items",
            "neri.collect(async (after = 0) => ({ items: Array(50_000 + after).fill(0), next: after === 0 ? 1 : null }))" to "more than 100000 entries"
        )) failure { run("return $call", "history.read") }.let { assertTrue("$call: $it", words in it) }
        assertEquals("nothing asked, nothing read", "[]", run("return history.of([])", "history.read"))
        val most = "return (await neri.collect(async (after = 0) => ({ items: Array(50_000).fill(0), next: after === 0 ? 1 : null }))).length"
        assertEquals("exactly as many as allowed", "100000", run(most, "history.read"))
    }

    @Test
    fun aModThatAsksTooOftenHasToWait() = runBlocking {
        val message = failure { run("for (let i = 0; i < 1201; i++) await history.of(song)", "history.read") }
        assertTrue(message, "history reads" in message)
        val quota = ModQuota(1, "reads") { 0L }
        quota.take("a")
        quota.take("b")
        assertTrue("too many reads" in failure { quota.take("a") })
    }

    @Test
    fun aTrialNeverSeesTheRealHistory() = runBlocking {
        val mod = install(
            """
            const { items } = await history.songs({ days: 60 })
            const real = (await downloads.list()).items.length
            return [items.map((it) => it.song.title), (await history.summary()).undated, await history.of(items.map((it) => it.song)), real]
            """,
            "history.read", "downloads.read"
        )
        val trials = ModTrials(harness.manager)
        val result = trials.run(mod.id, checkNotNull(trials.of(mod).firstOrNull { it.kind == ModTrial.Kind.Menu }), "", playing = null)
        assertTrue("${result.error} ${result.value}", "示例歌曲" in result.value.toString() && "听过" !in result.value.toString())
        assertTrue("nothing was read from the app", data.queries.isEmpty())
        assertTrue("tapped by the user it is the real one", "听过 0" in click())
    }

    /** 试运行结束以后定时器才响，或者平时读到的还留在变量里，都不能让真的记录出现在试运行里 */
    @Test
    fun neitherTimersNorVariablesCarryTheHistoryIntoATrial() = runBlocking {
        val mod = install(
            """
            const titles = async () => (await history.songs()).items.map((it) => it.song.title)
            setTimeout(async () => console.log('later ' + await titles()), 300)
            globalThis.kept ??= await titles()
            return globalThis.kept
            """,
            "history.read"
        )
        suspend fun later(title: String) = harness.waitFor("$title in the log") { "later $title" in harness.log(ID) }
        assertTrue("听过 0" in click())
        later("听过 0")
        data.queries.clear()
        val trials = ModTrials(harness.manager)
        val result = trials.run(mod.id, checkNotNull(trials.of(mod).firstOrNull { it.kind == ModTrial.Kind.Menu }), "", playing = null)
        assertTrue("${result.error} ${result.value}", "示例歌曲" in result.value.toString() && "听过" !in result.value.toString())
        later("示例歌曲")
        assertTrue("nothing was read from the app", data.queries.isEmpty())
        assertTrue("the user gets the real one again", "听过 0" in click())
    }

    /** 四种顺序都要试得出来，和真的一样 */
    @Test
    fun theSamplesAreSortedAsAsked() = runBlocking {
        val samples = SampleHistory(LocalDate.of(2026, 3, 20))
        for (order in ModHistoryOrder.entries) {
            val query = ModHistoryQuery(order = order, limit = 100)
            val songs = samples.songs(query)
            fun rank(songs: List<ModPlayedSong>): Long = when (order) {
                ModHistoryOrder.Plays -> songs.sumOf { it.plays.count }
                ModHistoryOrder.Time -> songs.sumOf { it.plays.listenMs }
                ModHistoryOrder.Recent -> songs.maxOf { it.plays.lastAt }
                ModHistoryOrder.First -> -songs.minOf { it.plays.firstAt }
            }
            val lists = mapOf(
                "songs" to songs.map { rank(listOf(it)) },
                "artists" to samples.artists(query).map { artist -> rank(songs.filter { it.song.artist == artist.name }) },
                "albums" to samples.albums(query).map { album -> rank(songs.filter { it.song.album == album.name }) }
            )
            for ((what, ranks) in lists) assertEquals("$what by $order", ranks.sortedDescending() to true, ranks to (ranks.size > 1))
        }
    }

    /** 列表里说听过几次，单独问那首歌就要是同样的几次 */
    @Test
    fun theSamplesKnowTheirOwnSongs() = runBlocking {
        val samples = SampleHistory(LocalDate.of(2026, 3, 20))
        val listed = samples.songs(ModHistoryQuery(limit = 100))
        fun ModPlays?.numbers() = this?.run { listOf(count, listenMs, firstAt, lastAt) }
        assertEquals(6, listed.size)
        assertEquals(listed.map { it.plays.numbers() }, samples.of(listed.map { it.song }).map { it.numbers() })
        val strangers = samples.of(listOf(harness.services.song, harness.services.song.copy(id = 5L)))
        assertEquals("any other song is either heard or not", listOf(true, false), strangers.map { it != null })
    }

    @Test
    fun downloadedSongsAreListedWithoutTheirFiles() = runBlocking {
        val answer = run(
            """
            const page = await downloads.list({ query: '下载', limit: 2 })
            const all = await neri.collect((after) => downloads.list({ after, limit: 2 }))
            const { song: first, ...rest } = page.items[0]
            return [page.songs, page.sizeBytes, page.next, first.title, rest, all.length, await downloads.has(first), await downloads.has([song, first])]
            """,
            "downloads.read"
        )
        assertEquals("""[5,50,2,"下载 0",{"sizeBytes":10,"format":"flac","downloadedAt":5},5,true,[false,true]]""", answer)
    }

    @Test
    fun theUserAgreesToEveryDownloadAndDeletion() = runBlocking {
        val body = """
            const { items } = await downloads.list({ limit: 2 })
            const deleted = await downloads.delete(items.map((it) => it.song))
            const started = await downloads.start([song, song, ...(await downloads.list()).items.map((it) => it.song)])
            return [deleted, started]
        """
        assertEquals("[2,1]", run(body, "downloads.read", "downloads.write"))
        assertEquals(listOf("deleteFiles:下载 0,下载 1", "download:晴天"), calls.toList())
        assertEquals(
            listOf(ModConsentAction.DeleteDownloads to 2, ModConsentAction.StartDownloads to 1),
            data.asked.map { it.action to it.songs.size }
        )
        assertTrue("deleted 2 downloaded songs" in harness.log(ID))
        calls.clear()
        harness.services.answer = null
        val declined = runCatching { click() }.exceptionOrNull() as ModCallException
        assertEquals("the user did not agree" to ModCallException.DECLINED, declined.message to declined.code)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun nothingIsDeletedWithoutATap() = runBlocking {
        install("await downloads.delete((await downloads.list()).items.map((it) => it.song))", "downloads.read", "downloads.write")
        assertTrue("tapped" in failure { harness.manager.runTask(ID, "task") })
        harness.manager.uninstall(ID)
        install("await library.delete(2)", "library.write")
        assertTrue("tapped" in failure { harness.manager.runTask(ID, "task") })
        assertTrue(calls.isEmpty() && data.asked.isEmpty())
    }

    /** 说明里写的是用户点了才做。AI 工具能一遍遍地试，不能让下载和删除的确认一直跳出来 */
    @Test
    fun aRunStartedByAnAiToolNeitherDownloadsNorDeletes() = runBlocking {
        val refusal = "a run started by an AI tool cannot download or delete anything, the user has to tap it on the phone"
        for (body in listOf(
            "return downloads.start(song)", "return downloads.delete((await downloads.list()).items.map((it) => it.song))", "return library.delete(2)"
        )) {
            install(body, "downloads.read", "downloads.write", "library.write")
            assertEquals(body, refusal, failure { harness.manager.runMenuItem(ID, "go", ModSubject.Song(harness.services.song), ModTrigger.Trial) })
            harness.manager.uninstall(ID)
        }
        assertTrue(calls.isEmpty() && data.asked.isEmpty())
    }

    @Test
    fun aWholePlaylistCanBeChanged() = runBlocking {
        val body = "return [await library.rename(2, ' 开车时听的歌很多很多首 '), await library.reorder(2, [song]), await library.delete(2)]"
        assertEquals("""["开车时听的歌很多很多",null,null]""", run(body, "library.write"))
        assertEquals(listOf("rename:2:开车时听的歌很多很多首", "reorder:2:晴天", "deletePlaylist:2"), calls.toList())
        assertEquals("歌单 2" to 3, data.asked.single().let { it.title to it.songCount })
        assertTrue("belongs to the app" in failure { run("await library.delete(1)", "library.write") })
        assertTrue("needs a title" in failure { run("await library.rename(2, ' ')", "library.write") })
        harness.services.answer = null
        assertEquals("the user did not agree", failure { run("await library.delete(2)", "library.write") })
        assertEquals("nothing else happened", 3, calls.size)
    }

    @Test
    fun savedPlaylistsAndArtistsCanBeReadAndChanged() = runBlocking {
        val answer = run(
            """
            const [list] = await library.saved('playlist')
            const songs = await library.savedSongs(list)
            await library.save({ platform: 'bilibili', kind: 'artist', id: '7', title: ' 某歌手 ' })
            await library.unsave(list)
            const { platform: from, ...rest } = list
            return [from, rest, songs.length, await library.isSaved(list), (await library.saved()).map((it) => it.kind)]
            """,
            "library.read", "library.write"
        )
        assertEquals(
            """["netease",{"kind":"playlist","id":"9","title":"别人的歌单","creator":"某人","songCount":2,"coverUrl":"https://p/9.jpg",""" +
                """"editable":false,"savedAt":1000},2,false,["artist","artist"]]""",
            answer
        )
        assertEquals(listOf("save:bilibili:artist:7:某歌手:0", "unsave:netease:playlist:9"), calls.toList())
        assertTrue("use one of playlist, album, artist" in failure { run("return library.saved('song')", "library.read") })
    }

    @Test
    fun whatThePlatformShowsCanBeReadAndSaved() = runBlocking {
        val body = """
            const [list] = await platform.collections('netease', 'playlists')
            await library.save(list)
            const songs = await platform.songsOf(list)
            const words = await platform.lyrics(songs[0])
            return [await platform.offers('netease'), list.id, list.editable, list.coverUrl, songs.length, (await platform.tracks('netease', 'daily')).length,
              (await platform.song('netease', '101')).title, await platform.song('netease', '1'), words.translated, await platform.lyrics(songs[1])]
        """
        assertEquals(
            """[["playlists","daily","lyrics"],"season:3",false,"http://c/3.jpg",4,3,"听过 1",null,"[00:01.00]lyric",null]""",
            run(body, "platform.read", "library.write")
        )
        assertEquals(listOf("save:netease:playlist:season:3:合集:4"), calls.toList())
        assertTrue("no followed" in failure { run("return platform.collections('netease', 'followed')", "platform.read") })
        for (id in listOf("a/b", "1?x=2", "")) {
            assertTrue("that id did not come from the app" in failure { run("return platform.song('netease', '$id')", "platform.read") })
        }
    }

    @Test
    fun everyKindOfDataHasItsOwnPermission() = runBlocking {
        for ((call, permission) in mapOf(
            "history.summary()" to ModPermission.HistoryRead, "history.of(song)" to ModPermission.HistoryRead,
            "downloads.list()" to ModPermission.DownloadsRead, "downloads.has(song)" to ModPermission.DownloadsRead,
            "downloads.start(song)" to ModPermission.DownloadsWrite, "downloads.delete(song)" to ModPermission.DownloadsWrite,
            "library.saved()" to ModPermission.LibraryRead, "library.isSaved({ platform: 'netease', kind: 'album', id: '1' })" to ModPermission.LibraryRead,
            "library.rename(2, 'x')" to ModPermission.LibraryWrite, "library.delete(2)" to ModPermission.LibraryWrite,
            "library.unsave({ platform: 'netease', kind: 'album', id: '1' })" to ModPermission.LibraryWrite,
            "platform.collections('netease', 'playlists')" to ModPermission.PlatformRead, "platform.lyrics(song)" to ModPermission.PlatformRead,
            "platform.offers('netease')" to ModPermission.PlatformRead
        )) assertTrue(call, permission.id in failure { run("return $call", "player.read") })
        val saving = failure { run("await library.save({ platform: 'netease', kind: 'album', id: '1', title: 'x' })", "library.write") }
        assertTrue(saving, ModPermission.PlatformRead.id in saving)
        assertTrue(calls.isEmpty() && data.asked.isEmpty())
        assertFalse(data.saved.any { it.id == "1" })
    }
}
