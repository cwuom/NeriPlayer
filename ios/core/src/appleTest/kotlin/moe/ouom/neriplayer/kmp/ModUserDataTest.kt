package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.ouom.neriplayer.kmp.library.DownloadRecord
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.ListeningOrder
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.localDate
import moe.ouom.neriplayer.kmp.library.localDay
import moe.ouom.neriplayer.kmp.library.localDayStart
import moe.ouom.neriplayer.kmp.mod.ModQuestionKind
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.playback.ListeningSession

/** 模组读收听记录和平台收藏，管下载、歌单和收藏。平台的回答都是假的 */
internal class ModUserDataTest : ModTestCase() {
    /** 地址里的一段对应一份回答，都对不上时用 [answer] */
    private val replies = LinkedHashMap<String, (HttpRequest) -> String>()

    override fun reply(request: HttpRequest): String = replies.entries.firstOrNull { it.key in request.url }?.value?.invoke(request) ?: answer

    private fun song(id: Int, title: String = "歌 $id", platform: Platform = Platform.NETEASE) = Song(
        platform, id = "$id", title = title, artist = if (id % 2 == 0) "双" else "单", album = "专辑 ${id % 3}", durationMs = 200_000, coverUrl = "https://p1.music.126.net/$id.jpg"
    )

    /** [run] 用菜单点一下才会跑，返回的内容写进日志 */
    private suspend fun installed(vararg rights: String, run: String): String = install(
        "/**\n * @neri 1\n * @id com.example.data\n * @name 数据\n * @permission ui.menu\n" + rights.joinToString("") { " * @permission $it\n" } + " */\n" + """
            neri.menu({ id: 'run', title: '运行', onClick: async (song) => {
              const say = (value) => console.log(JSON.stringify(value))
              const fails = async (action) => { try { await action(); say('did not fail') } catch (error) { say(error.message) } }
              $run
              console.log('end')
            } })
        """.trimIndent(), *rights
    )

    /** 点一下，[during] 在等结果时调用，返回这次写的日志 */
    private suspend fun tap(id: String, during: suspend () -> Unit = {}): List<String> {
        core.mods.clearLogs(id)
        core.mods.runMenu(core.mods.menu(core.mods.about(song(1))).single(), core.mods.about(song(1)))
        until("the mod is done") {
            during()
            core.mods.logs(id).any { it.message == "end" || it.isError }
        }
        return core.mods.logs(id).asReversed().map { it.message }.filterNot { it == "end" }
    }

    /** 弹窗一出来就答应，记下问的是什么 */
    private fun agreeing(asked: MutableList<Pair<ModQuestionKind, String>>): suspend () -> Unit = {
        surface.question?.let {
            surface.question = null
            asked += it.kind to "${it.title} ${it.lines.joinToString()} ${it.count}"
            it.confirm()
        }
    }

    @Test
    fun aModReadsTheSameNumbersAsTheStatisticsPage() = withMods {
        val dayMs = 86_400_000L
        var time = localDayStart(kotlin.time.Clock.System.now().toEpochMilliseconds() - 2 * dayMs) + dayMs / 2
        val stats = ListeningStore(LibraryContext(database) { time })
        stats.record(song(1), 90_000, ListeningSession())
        stats.record(song(2), 60_000, ListeningSession())
        time += dayMs
        stats.record(song(2), 60_000, ListeningSession())
        stats.record(song(3), 40_000, ListeningSession())
        val (first, second) = localDay(time - dayMs) to localDay(time)
        val id = installed(
            "history.read",
            run = """
                const names = (page) => [page.items.map((it) => (it.song?.title ?? it.name ?? it.day) + ' ' + it.plays + ' ' + it.listenMs), page.next]
                const all = await neri.history.summary()
                say([all.songs, all.artists, all.albums, all.plays, all.listenMs, all.activeDays, all.undated, all.firstAt])
                say((await neri.history.summary({ from: '${localDate(second)}', to: '${localDate(second)}' })).listenMs)
                for (const sort of ['plays', 'time', 'recent', 'first']) say(names(await neri.history.songs({ sort })))
                say((await neri.collect((after) => neri.history.songs({ after, limit: 1 }))).map((it) => it.song.title))
                say((await neri.history.records({ limit: 2 })).items.map((it) => [it.day, it.song.title, it.plays, it.listenMs]))
                say(names(await neri.history.artists({ sort: 'time' })))
                say(names(await neri.history.albums()))
                say(names(await neri.history.days()))
                say((await neri.history.of([song, { ...song, id: '99' }])).map((it) => it && it.listenMs))
            """
        )
        val said = tap(id)
        val report = core.listening(null, ListeningOrder.PLAYS, 10)
        assertEquals(
            listOf(
                "[${report.songCount},${report.artistCount},${report.albumCount},${report.playCount},${report.totalMs},${report.activeDays},false,${time - dayMs}]",
                "100000",
                """[["歌 2 2 120000","歌 1 1 90000","歌 3 1 40000"],null]""",
                """[["歌 2 2 120000","歌 1 1 90000","歌 3 1 40000"],null]"""
            ), said.take(4)
        )
        assertEquals(4 to 250_000L, report.playCount to report.totalMs)
        assertEquals("""["歌 2","歌 1","歌 3"]""", said[6])
        assertEquals("""[["${localDate(second)}","歌 2",1,60000],["${localDate(second)}","歌 3",1,40000]]""", said[7])
        assertEquals("""[["单 2 130000","双 2 120000"],null]""", said[8])
        assertEquals("""[["专辑 2 2 120000","专辑 1 1 90000","专辑 0 1 40000"],null]""", said[9])
        assertEquals("""[["${localDate(second)} 2 100000","${localDate(first)} 2 150000"],null]""", said[10])
        assertEquals("[90000,null]", said[11])
    }

    @Test
    fun aModManagesDownloadsOnlyAfterTheUserAgreed() = withMods {
        core.saveDownload(DownloadRecord(song(2), "双 - 歌 2.FLAC", 5_000, "audio/flac", "lossless"))
        core.saveDownload(DownloadRecord(song(3), "奇怪的名字", 7_000, null, null))
        val id = installed(
            "downloads.read", "downloads.write",
            run = """
                const page = await neri.downloads.list()
                say([page.songs, page.sizeBytes, page.items.map((it) => it.song.title + ' ' + it.format + ' ' + it.sizeBytes).sort(), page.items[0].downloadedAt > 0])
                say(JSON.stringify(page).includes('奇怪的名字'))
                say((await neri.downloads.list({ query: '歌 3' })).items.map((it) => it.song.title))
                const two = page.items.find((it) => it.song.title === '歌 2').song
                say(await neri.downloads.has([song, two]))
                say(await neri.downloads.start([song, two]))
                say(await neri.downloads.delete([song, two]))
            """
        )
        val asked = mutableListOf<Pair<ModQuestionKind, String>>()
        assertEquals(
            listOf("""[2,12000,["歌 2 flac 5000","歌 3  7000"],true]""", "false", """["歌 3"]""", "[false,true]", "started the download of 1 songs", "1", "deleted 1 downloaded songs", "1"),
            tap(id, agreeing(asked))
        )
        assertEquals(listOf(ModQuestionKind.START_DOWNLOADS, ModQuestionKind.DELETE_DOWNLOADS), asked.map { it.first })
        assertEquals(listOf("1") to listOf("2"), surface.started.map { it.id } to surface.deleted.map { it.id })

        // 用户没同意时什么都不会发生
        val said = tap(id) {
            surface.question?.let {
                surface.question = null
                it.dismiss()
            }
        }
        assertTrue(said.none { it == "1" })
        assertEquals(1 to 1, surface.started.size to surface.deleted.size)
    }

    @Test
    fun aModChangesWholePlaylists() = withMods {
        val list = core.createPlaylist("旧名字")
        core.createPlaylist("已经有了")
        core.addToPlaylist(list, listOf(song(1), song(2), song(3)))
        val id = installed(
            "library.read", "library.write",
            run = """
                const lists = await neri.library.playlists()
                const mine = lists.find((it) => it.title === '旧名字')
                say(await neri.library.rename(mine.id, '已经有了'))
                const songs = await neri.library.songs(mine.id)
                await neri.library.reorder(mine.id, [songs.find((it) => it.title === '歌 3')])
                await fails(() => neri.library.reorder(mine.id, [{ ...song, id: '77' }]))
                await fails(() => neri.library.rename(lists.find((it) => it.favorites).id, '改不了'))
                await neri.library.delete(mine.id)
            """
        )
        val before = core.playlistSongs(list).map { it.id }
        val asked = mutableListOf<Pair<ModQuestionKind, String>>()
        var renamed = ""
        var order = emptyList<String>()
        val said = tap(id) {
            if (surface.question != null) {
                renamed = core.playlists().first { it.id == list }.name
                order = core.playlistSongs(list).map { it.id }
            }
            agreeing(asked)()
        }
        assertEquals("\"$renamed\"", said[0])
        assertTrue(renamed.startsWith("已经有了") && renamed != "已经有了")
        assertEquals("\"none of these songs are in the playlist\"", said[1])
        assertTrue("belongs to the app" in said[2])
        assertEquals(listOf("3") + (before - "3"), order)
        assertEquals(listOf(ModQuestionKind.DELETE_PLAYLIST), asked.map { it.first })
        assertTrue(core.playlists().none { it.id == list })
    }

    private suspend fun signInToNetease() {
        replies["/nuser/account/get"] = { """{"code":200,"profile":{"userId":7,"nickname":"小音"}}""" }
        core.signIn(Platform.NETEASE, mapOf("MUSIC_U" to "secret-cookie"))
    }

    @Test
    fun aModReadsWhatTheNeteaseAccountKeeps() = withMods {
        signInToNetease()
        replies["/user/playlist"] = {
            """{"code":200,"more":false,"playlist":[
                {"id":11,"name":"自己的","creator":{"userId":7,"nickname":"小音"},"trackCount":1},
                {"id":12,"name":"别人的","creator":{"userId":8,"nickname":"别人"},"trackCount":30,"coverImgUrl":"http://p1.music.126.net/c.jpg"}]}"""
        }
        replies["/recommend/songs"] = {
            """{"code":200,"data":{"dailySongs":[{"id":5,"name":"今天的歌","ar":[{"id":1,"name":"甲"}],"al":{"id":1,"name":"乙"},"dt":1000}]}}"""
        }
        replies["/song/lyric/v1"] = { """{"code":200,"lrc":{"lyric":"[00:01.00]你好"},"tlyric":{"lyric":"[00:01.00]hello"}}""" }
        replies["/artist/sublist"] = { """{"code":200,"hasMore":true,"data":[]}""" }
        replies["/cloud/get"] = { """{"code":301,"message":"小音的账号 7 需要登录"}""" }
        val id = installed(
            "platform.read", "library.read", "library.write",
            run = """
                say(await neri.platform.offers('netease'))
                const [other, ...rest] = await neri.platform.collections('netease', 'playlists')
                say([other, rest.length])
                const [today] = await neri.platform.tracks('netease', 'daily')
                say(today.title)
                say(await neri.platform.lyrics(today))
                await fails(() => neri.platform.collections('netease', 'artists'))
                await fails(() => neri.platform.tracks('netease', 'cloud'))
                await fails(() => neri.platform.tracks('netease', 'later'))
                await fails(() => neri.platform.tracks('bilibili', 'later'))
            """
        )
        val said = tap(id)
        assertEquals("""["playlists","albums","artists","recommended","daily","cloud","lyrics"]""", said[0])
        assertEquals(
            """[{"platform":"netease","kind":"playlist","id":"12","title":"别人的","creator":"别人","songCount":30,"coverUrl":"https://p1.music.126.net/c.jpg","editable":false},0]""",
            said[1]
        )
        assertEquals("\"今天的歌\"", said[2])
        assertEquals("""{"lyric":"[00:01.00]你好","translated":"[00:01.00]hello","romanized":null}""", said[3])
        // 没读完整的名单不能当成全部，平台的原话也不能带给模组
        assertTrue("NetEase" in said[4], said[4])
        assertFalse("小音" in said[5] || "did not fail" in said[5], said[5])
        assertEquals("\"netease has no later to list, use one of daily, cloud\"", said[6])
        assertTrue("sign" in said[7], said[7])
        assertFalse(said.any { "secret-cookie" in it })
    }

    @Test
    fun aModKeepsCollectionsInTheLibrary() = withMods {
        signInToNetease()
        replies["/v1/album/"] = {
            """{"code":200,"album":{"id":21,"name":"叶惠美","artist":{"id":1,"name":"周杰伦"},"size":1},
                "songs":[{"id":186016,"name":"晴天","ar":[{"id":1,"name":"周杰伦"}],"al":{"id":21,"name":"叶惠美"},"dt":269000}]}"""
        }
        core.setCollectionSaved(CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, "31", "自己收藏的", "别人", trackCount = 9), true)
        val id = installed(
            "platform.read", "library.read", "library.write",
            run = """
                const album = { platform: 'netease', kind: 'album', id: '21', title: '叶惠美', creator: '周杰伦' }
                say(await neri.library.isSaved(album))
                await neri.library.save(album)
                say(await neri.library.isSaved(album))
                say((await neri.library.savedSongs(album)).map((it) => it.title))
                const saved = await neri.library.saved()
                say(saved.map((it) => [it.kind, it.id, it.title, it.songCount, it.savedAt > 0]))
                const [playlist] = await neri.library.saved('playlist')
                await fails(() => neri.library.savedSongs(playlist))
                await neri.library.save({ platform: 'youtube', kind: 'artist', id: 'UCabc', title: '歌手' })
                await fails(() => neri.library.save({ platform: 'bilibili', kind: 'artist', id: 'abc', title: '不是编号' }))
                await fails(() => neri.library.save({ platform: 'local', kind: 'artist', id: '1', title: '不支持' }))
                await neri.library.unsave(playlist)
                await fails(() => neri.library.savedSongs(playlist))
            """
        )
        val said = tap(id)
        assertEquals(listOf("false", "true", """["晴天"]"""), said.take(3))
        assertEquals("""[["album","21","叶惠美",1,true],["playlist","31","自己收藏的",9,true]]""", said[3])
        assertTrue("were not kept" in said[4], said[4])
        assertEquals("\"abc is not the id of any artist\"", said[5])
        assertEquals("\"the app cannot save artists from local\"", said[6])
        assertEquals("\"31 is not saved in the app\"", said[7])
        assertEquals(listOf(Platform.YOUTUBE to "UCabc", Platform.NETEASE to "21"), core.savedCollections().map { it.platform to it.id })
        // 收藏的专辑能照常打开
        assertEquals(CollectionKind.ALBUM, core.savedCollections().last().kind)
    }

    @Test
    fun aVideoSeriesIsReadAndSavedWithItsOwnerKeptAway() = withMods {
        replies["/web-interface/nav"] = {
            """{"code":0,"data":{"isLogin":true,"mid":6,"uname":"小音","wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}"""
        }
        replies["/fav/folder/collected/list"] = {
            """{"code":0,"data":{"count":2,"list":[
                {"id":3301,"title":"现场合集","cover":"http://i0.hdslb.com/a.jpg","media_count":1,"type":21,"mid":99887,"upper":{"mid":99887,"name":"UP"}},
                {"id":8802,"title":"失效了","cover":"","media_count":3,"type":11,"state":1,"upper":{"mid":5,"name":"另一位"}}]}}"""
        }
        replies["/seasons_archives_list"] = {
            """{"code":0,"data":{"meta":{"name":"现场合集"},"page":{"total":1,"page_num":1,"page_size":30},"archives":[{"aid":170001,"bvid":"BV17x411w7KC","title":"一首歌","pic":"http://i0.hdslb.com/b.jpg","duration":200}]}}"""
        }
        core.signIn(Platform.BILIBILI, mapOf("SESSDATA" to "secret-cookie"))
        val id = installed(
            "platform.read", "library.read", "library.write",
            run = """
                const all = await neri.platform.collections('bilibili', 'playlists')
                say(all)
                say((await neri.platform.songsOf(all[0])).map((it) => [it.title, it.id]))
                await neri.library.save(all[0])
                say(await neri.library.saved())
            """
        )
        val said = tap(id)
        assertTrue(""""id":"season:3301","title":"现场合集","creator":"UP"""" in said[0] && "失效了" !in said[0], said[0])
        assertTrue("一首歌" in said[1], said[1])
        assertTrue(said.none { "99887" in it }, "发布者的编号不该给模组")
        val ref = core.savedCollections().single()
        assertEquals(listOf("3301", "99887"), listOf(ref.id, ref.ownerId))
        assertEquals(CollectionKind.SEASON, ref.kind)
        assertNull(surface.question)
    }

    private fun youTubeArtist(id: String) = """{"musicTwoRowItemRenderer":{"title":{"simpleText":"歌手 $id"},"subtitle":{"simpleText":"12K"},
        "navigationEndpoint":{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}}}"""

    private fun youTubeGrid(items: String, next: String?) = """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
        {"gridRenderer":{"items":[$items]${next?.let { ""","continuations":[{"nextContinuationData":{"continuation":"$it"}}]""" }.orEmpty()}}}]}}}}]}}}"""

    @Test
    fun aModReadsYouTubeOnlyWhenTheListIsComplete() = withMods {
        var next: String? = null
        replies["youtube.com/youtubei/v1/account/account_menu"] = { "{}" }
        replies["RotateCookies"] = { "" }
        replies["/oembed"] = { """{"title":"一个视频","author_name":"某人 - Topic"}""" }
        replies["youtubei/v1/next"] = {
            """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[
                {"tabRenderer":{"title":"Lyrics","endpoint":{"browseEndpoint":{"browseId":"MPLYt_abc"}}}}]}}}}}"""
        }
        replies["youtubei/v1/browse"] = { request ->
            val body = request.body!!.decodeToString()
            when {
                "MPLYt_abc" in body -> """{"contents":{"sectionListRenderer":{"contents":[{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"第一行\n第二行"}]}}}]}}}"""
                else -> youTubeGrid(youTubeArtist("UCone"), next)
            }
        }
        replies["youtube.com/"] = {
            """<script>ytcfg.set({"LOGGED_IN":true,"INNERTUBE_API_KEY":"k","INNERTUBE_CLIENT_VERSION":"1.20990101.01.00","VISITOR_DATA":"v","SESSION_INDEX":"0"});</script>"""
        }
        core.signIn(Platform.YOUTUBE, mapOf("SAPISID" to "secret-cookie", "SID" to "s", "HSID" to "h", "SSID" to "ss", "APISID" to "a", "__Secure-3PSID" to "p", "__Secure-3PAPISID" to "secret-cookie"))
        val id = installed(
            "platform.read",
            run = """
                say(await neri.platform.offers('youtube'))
                const video = await neri.platform.song('youtube', 'abcdefghijk')
                say([video.title, video.artist])
                say((await neri.platform.lyrics(video)).lyric)
                try { say((await neri.platform.collections('youtube', 'artists')).map((it) => it.id + ' ' + it.kind)) } catch (error) { say(error.message) }
            """
        )
        val whole = tap(id)
        assertEquals(listOf("""["artists","recommended","lyrics"]""", """["一个视频","某人"]""", """"第一行\n第二行"""", """["UCone artist"]"""), whole)
        // 平台说还有，后面却总是同一页
        next = "again"
        assertTrue("YouTube Music" in tap(id).last())
        // 用户关掉了这个平台，就当没有它
        core.content = core.content.copy(usesYouTube = false)
        assertTrue("there is no platform called youtube" in tap(id).last())
    }
}
