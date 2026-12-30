package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.bilibili.BiliCollections
import moe.ouom.neriplayer.kmp.bilibili.BiliSignature
import moe.ouom.neriplayer.kmp.bilibili.BiliVideoId
import moe.ouom.neriplayer.kmp.bilibili.parseClock
import moe.ouom.neriplayer.kmp.bilibili.plainText
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.httpsUrl
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.percentEncode
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.netease.toNeteaseSong
import moe.ouom.neriplayer.kmp.subsonic.ServerAccount
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi

class PlatformParsingTest {
    @Test
    fun bilibiliIdsClockAndText() {
        assertEquals("BV1L9Uoa9EUx", BiliVideoId.fromAid(111298867365120L))
        assertEquals("BV17x411w7KC", BiliVideoId.fromAid(170001L))
        for (aid in listOf(1L, 170001L, 111298867365120L)) assertEquals(aid, BiliVideoId.toAid(BiliVideoId.fromAid(aid)))
        assertEquals(null, BiliVideoId.toAid("BV1ab"))
        assertEquals(BiliVideoId.fromAid(900_123) to 3, BiliVideoId.legacy(BiliVideoId.fromAid(900_123L * 10_000 + 3)))
        for (aid in listOf(170001L, 1_906_000_001L, 111298867365120L)) assertEquals(null, BiliVideoId.legacy(BiliVideoId.fromAid(aid)))
        assertEquals(225L, parseClock("3:45"))
        assertEquals(3_725L, parseClock("1:02:05"))
        assertEquals(0L, parseClock("abc"))
        assertEquals("周杰伦 & 晴天", plainText("<em class=\"keyword\">周杰伦</em> &amp; 晴天"))
    }

    /** 社区文档公开的样例，密钥和结果都是固定值 */
    @Test
    fun bilibiliSignatureMatchesTheDocumentedExample() {
        val key = BiliSignature.mixinKey(
            "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
            "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
        )
        assertEquals("ea1db124af3c7062474693fa704f4ff8", key)
        val query = BiliSignature.sign(mapOf("foo" to "114", "bar" to "514", "zab" to "1919810"), key, 1702204169)
        assertEquals("bar=514&foo=114&wts=1702204169&zab=1919810&w_rid=8f6f2b5b3d485fe1886cec6a0be8c5d4", query)
    }

    @Test
    fun urlsAreEncodedAndUpgraded() {
        assertEquals("a%20b%26%E6%AD%8C~-_.", percentEncode("a b&歌~-_."))
        assertEquals("https://p1.music.126.net/x.jpg", httpsUrl("http://p1.music.126.net/x.jpg"))
        assertEquals("https://i0.hdslb.com/y.png", httpsUrl("//i0.hdslb.com/y.png"))
        assertNull(httpsUrl(""))
    }

    @Test
    fun neteaseSongsParseBothShapes() {
        val modern = parseJsonObject("""{"id":186016,"name":"晴天","ar":[{"id":6452,"name":"周杰伦"}],"al":{"id":18905,"name":"叶惠美","picUrl":"http://p3.music.126.net/a.jpg"},"dt":269000,"fee":8}""").toNeteaseSong()!!
        val legacy = parseJsonObject("""{"id":186016,"name":"晴天","artists":[{"id":6452,"name":"周杰伦"}],"album":{"id":18905,"name":"叶惠美","picUrl":"http://p3.music.126.net/a.jpg"},"duration":269000}""").toNeteaseSong()!!
        assertEquals(modern.copy(requiresMembership = false), legacy.copy(requiresMembership = false))
        assertEquals("netease:186016", modern.key)
        assertEquals("https://p3.music.126.net/a.jpg", modern.coverUrl)
        assertNull(parseJsonObject("""{"name":"没有编号"}""").toNeteaseSong())
    }

    @Test
    fun serverAddressesAreNormalized() {
        assertEquals("https://music.example.com", SubsonicApi.normalizeBaseUrl(" music.example.com/ "))
        assertEquals("http://192.168.1.2:4533", SubsonicApi.normalizeBaseUrl("http://192.168.1.2:4533/rest/"))
        assertNull(SubsonicApi.normalizeBaseUrl("ftp://x"))
        assertNull(SubsonicApi.normalizeBaseUrl("   "))
    }

    @Test
    fun subsonicSearchAndStreamNeverSendThePlainPassword() = runTest {
        val http = FakeHttp {
            """{"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"song":[{"id":"s1","title":"歌","artist":"人","album":"辑","duration":61,"coverArt":"c1","suffix":"flac","contentType":"audio/flac"}]}}}"""
        }
        val api = SubsonicApi(http)
        api.setAccounts(listOf(ServerAccount("acc", "家", "https://music.example.com", "user", "s3cret-pass")))
        val found = api.search("acc", "歌", SearchKind.SONGS, 0).songs.single()
        assertEquals("subsonic:acc/s1", found.key)
        assertEquals(61_000L, found.durationMs)
        val stream = api.resolve(found)
        assertTrue("/rest/stream" in stream.url || "/rest/download" in stream.url)
        val cover = api.coverUrl(found.coverUrl!!, 300)!!
        assertTrue((http.requests.map { it.url } + stream.url + cover).none { "s3cret-pass" in it })
    }

    @Test
    fun serverPlaylistsAndFavoritesListEachSongOnce() = runTest {
        val songs = """[{"id":"s1","title":"一"},{"id":"s2","title":"二"},{"id":"s1","title":"一"}]"""
        val http = FakeHttp { request ->
            val content = if ("/rest/getStarred2" in request.url) """"starred2":{"song":$songs}""" else """"playlist":{"id":"p1","name":"通勤","entry":$songs}"""
            """{"subsonic-response":{"status":"ok","version":"1.16.1",$content}}"""
        }
        val api = SubsonicApi(http)
        api.setAccounts(listOf(ServerAccount("acc", "家", "https://music.example.com", "user", "pass")))
        val playlist = CollectionRef(Platform.SUBSONIC, CollectionKind.PLAYLIST, "acc/p1", "通勤")
        assertEquals(listOf("一", "二"), api.starred("acc").songs.map { it.title })
        assertEquals(listOf("一", "二"), api.detail(playlist).songs.map { it.title })
    }

    /** 一页里有一首缺了标题，后面的页还要接着读 */
    @Test
    fun aDamagedRowDoesNotEndTheList() = runTest {
        val http = FakeHttp { request ->
            fun rows(count: Int) = (1..count).joinToString(",") { if (it == 3) """{"id":"broken"}""" else """{"id":"s$it","title":"歌$it"}""" }
            val content = if ("/rest/search3" in request.url) """"searchResult3":{"song":[${rows(30)}]}""" else """"songsByGenre":{"song":[${rows(100)}]}"""
            """{"subsonic-response":{"status":"ok","version":"1.16.1",$content}}"""
        }
        val api = SubsonicApi(http)
        api.setAccounts(listOf(ServerAccount("acc", "家", "https://music.example.com", "user", "pass")))
        val found = api.search("acc", "歌", SearchKind.SONGS, 0)
        assertEquals(29 to true, found.songs.size to found.hasMore)
        val genre = api.genreSongs(CollectionRef(Platform.SUBSONIC, CollectionKind.GENRE, "acc/摇滚", "摇滚"), 0)
        assertEquals(99 to "100", genre.songs.size to genre.cursor)
    }

    @Test
    fun unknownServerCoverHasNoAddress() = runTest {
        val api = SubsonicApi(FakeHttp { "{}" })
        assertNull(api.coverUrl("subsonic-cover:gone/c1", 300))
    }

    @Test
    fun bilibiliPartsBecomeSongs() = runTest {
        val http = FakeHttp { request ->
            when {
                "/web-interface/wbi/view" in request.url -> """{"code":0,"data":{"bvid":"BV1xx","aid":1,"title":"合集","pic":"http://i0.hdslb.com/p.jpg","owner":{"mid":1,"name":"UP"},"pages":[{"cid":11,"page":1,"part":"第一首","duration":60},{"cid":12,"page":2,"part":"第二首","duration":70}]}}"""
                else -> """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"},"nav":{"img":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}"""
            }
        }
        val detail = BiliApi(http)
            .video(CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, "BV1xx", "合集"))
        assertEquals(listOf("bili:BV1xx:11", "bili:BV1xx:12"), detail.songs.map(Song::key))
        assertEquals(70_000L, detail.songs[1].durationMs)
        assertEquals(AudioQuality.HIGH, AudioQuality.fromName("nope"))
    }

    /** 从搜索结果和从视频页点开的是同一首，不能收藏出两份；知道是哪一 P 以后也不用再问 */
    @Test
    fun aVideoWithOnePartIsTheSameSongEverywhere() = runTest {
        val http = FakeHttp { request ->
            when {
                "/web-interface/wbi/view" in request.url -> """{"code":0,"data":{"bvid":"BV1xx","title":"一首歌","owner":{"mid":1,"name":"UP"},"pages":[{"cid":11,"page":1,"part":"P1","duration":60}]}}"""
                else -> NAV
            }
        }
        val api = BiliApi(http)
        val song = api.video(CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, "BV1xx", "一首歌")).songs.single()
        assertEquals("bili:BV1xx" to "一首歌", song.key to song.title)
        assertEquals(11L, api.partOf(song))
        assertTrue(http.requests.none { "pagelist" in it.url })
    }

    /** 被风控拦下来不能说成登录失效 */
    @Test
    fun aBlockedProfileIsNotASignedOutOne() = runTest {
        suspend fun profile(answer: String) = BiliApi(FakeHttp { if ("/nav" in it.url) answer else """{"code":0,"data":{"b_3":"x","b_4":"y"}}""" }).profile()
        for (blocked in listOf("""{"code":-352,"message":"风控校验失败"}""", """{"code":0,"data":{"v_voucher":"voucher_1"}}""")) {
            assertEquals(ErrorKind.RATE_LIMITED, assertFailsWith<NeriException> { profile(blocked) }.kind)
        }
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { profile("""{"code":0,"data":{}}""") }.kind)
        assertNull(profile("""{"code":-101,"data":{"isLogin":false}}"""))
        assertEquals("小音", profile("""{"code":0,"data":{"isLogin":true,"mid":7,"uname":"小音"}}""")?.name)
    }

    /** 标题有两种写法，下一页也有两种接法，少认一种就搜不全 */
    @Test
    fun everyShapeOfAYouTubeSearchIsRead() = runTest {
        fun row(id: String, title: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},"flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":$title}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"某人"}]}}}]}}"""
        fun more(token: String) = """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$token"}}}}"""
        val http = FakeHttp { request ->
            val body = request.body?.decodeToString().orEmpty()
            when {
                "second" in body -> """{"onResponseReceivedCommands":[{"appendContinuationItemsAction":{"continuationItems":[${row("c", """{"simpleText":"第三首"}""")}]}}]}"""
                "\"query\"" in body -> """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                    {"musicShelfRenderer":{"contents":[${row("a", """{"runs":[{"text":"第一首"}]}""")},${row("b", """{"simpleText":"第二首"}""")},${more("second")}]}}]}}}}]}}}"""
                else -> "{}"
            }
        }
        val api = YouTubeApi(http)
        val first = api.search("歌", null)
        assertEquals(listOf("第一首", "第二首"), first.songs.map { it.title })
        assertEquals("second", first.cursor)
        val second = api.search("歌", first.cursor)
        assertEquals(listOf("第三首" to "某人"), second.songs.map { it.title to it.artist })
        assertNull(second.cursor)
    }

    /** 不分段的写法里歌手和时长挤在一起；第一页整页都没有歌时，后面还可能有 */
    @Test
    fun aYouTubeSearchLooksPastEmptyPages() = runTest {
        fun more(token: String) = """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$token"}}}}"""
        fun row(id: String, details: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},"flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"simpleText":"歌$id"}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"simpleText":"$details"}}}]}}"""
        val rows = listOf(row("a", "Solo Artist • 3:20"), row("b", "Solo Artist • 12M views"), row("c", "歌曲 • 某人 • 4:05"), more("next")).joinToString(",")
        val http = FakeHttp { request ->
            if ("\"query\"" in request.body?.decodeToString().orEmpty()) """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"musicShelfRenderer":{"contents":[${more("next")}]}}]}}}}]}}}"""
            else """{"onResponseReceivedCommands":[{"appendContinuationItemsAction":{"continuationItems":[$rows]}}]}"""
        }
        val page = YouTubeApi(http).search("歌", null)
        assertEquals(listOf("Solo Artist" to 200_000L, "Solo Artist" to 0L, "某人" to 245_000L), page.songs.map { it.artist to it.durationMs })
        assertNull(page.cursor, "平台又给了同一页的标记")
        assertEquals(2, http.requests.size)
    }

    /** 没有歌曲分类的地区用综合结果，标题不分段的那些也要 */
    @Test
    fun mixedResultsWithPlainTitlesArePlayable() = runTest {
        fun row(title: String, id: String?) = """{"musicResponsiveListItemRenderer":{${id?.let { """"playlistItemData":{"videoId":"$it"},""" }.orEmpty()}"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":$title}}]}}"""
        val podcast = """{"runs":[{"text":"播客","navigationEndpoint":{"browseEndpoint":{"browseId":"MPSP1"}}}]}"""
        val http = FakeHttp { request ->
            if ("\"params\"" in request.body?.decodeToString().orEmpty()) "{}" else """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"itemSectionRenderer":{"contents":[${row("""{"simpleText":"单曲"}""", "a")},${row(podcast, "b")},${row("""{"simpleText":"主播"}""", null)}]}}]}}}}]}}}"""
        }
        assertEquals(listOf("单曲"), YouTubeApi(http).search("歌", null).songs.map { it.title })
    }

    @Test
    fun platformsHaveTheTiersOfAndroidExceptWhatCannotBePlayed() {
        fun keys(platform: Platform) = AudioQuality.options(platform).map { it.key(platform) }
        assertEquals(listOf("standard", "higher", "exhigh", "lossless", "hires", "jyeffect", "sky", "jymaster"), keys(Platform.NETEASE))
        assertEquals(listOf("low", "medium", "high", "lossless", "hires"), keys(Platform.BILIBILI))
        assertEquals(listOf("low", "medium", "high", "very_high"), keys(Platform.YOUTUBE))
        // 平台没有的档位往下找最近的一档
        assertEquals("exhigh", AudioQuality.HIGH.key(Platform.NETEASE))
        assertEquals("standard", AudioQuality.LOW.key(Platform.NETEASE))
        assertEquals("medium", AudioQuality.HIGHER.key(Platform.BILIBILI))
        assertEquals("very_high", AudioQuality.HIRES.key(Platform.YOUTUBE))
        // 从安卓带过来的设置可能选着杜比；一起听时别人在放杜比，也要认得
        assertEquals("hires", AudioQuality.DOLBY.key(Platform.BILIBILI))
        assertEquals(AudioQuality.DOLBY, AudioQuality.fromKey(Platform.BILIBILI, "dolby"))
        AudioQuality.options(Platform.NETEASE).forEach { assertEquals(it, AudioQuality.fromKey(Platform.NETEASE, it.key(Platform.NETEASE))) }
    }

    /** 登录着读自己的名单 */
    private suspend fun <T> FakeHttp.mine(read: suspend NeteaseLibrary.(session: Any) -> T): T {
        val transport = NeteaseTransport(this)
        transport.setCookies(mapOf("MUSIC_U" to "a", "__csrf" to "x"))
        return NeteaseLibrary(transport).read(checkNotNull(transport.pin()))
    }

    @Test
    fun cloudDriveFallsBackToUploadedTags() = runTest {
        val http = FakeHttp {
            """{"code":200,"count":2,"hasMore":false,"data":[
                {"songId":186016,"songName":"晴天","artist":"周杰伦","album":"叶惠美","simpleSong":{"id":186016,"name":"晴天","ar":[{"id":6452,"name":"周杰伦"}],"al":{"id":18905,"name":"叶惠美","picUrl":"http://p3.music.126.net/a.jpg"},"dt":269000}},
                {"songId":77,"songName":"自己录的歌","artist":"我","album":"","fileName":"a.mp3","simpleSong":{"id":77,"name":null,"ar":[{"id":0,"name":""}],"al":{"id":0,"name":null},"dt":61000}}]}"""
        }
        val drive = http.mine { cloudDrive(CollectionRef(Platform.NETEASE, CollectionKind.CLOUD_DRIVE, "0", "云盘"), it) }
        assertEquals(listOf("晴天" to "周杰伦", "自己录的歌" to "我"), drive.songs.map { it.title to it.artist })
        assertEquals("netease:77", drive.songs[1].key)
        assertEquals(listOf(269_000L, 61_000L), drive.songs.map { it.durationMs })
        assertEquals(1, http.requests.size)
    }

    /** 有时只给总数，不说还有没有下一页 */
    @Test
    fun aLongCloudDriveIsReadToTheEnd() = runTest {
        var page = 0
        val http = FakeHttp {
            val rows = if (++page == 1) 1..200 else 201..350
            """{"code":200,"count":350,"data":[${rows.joinToString(",") { """{"songId":$it,"songName":"歌$it","duration":1000}""" }}]}"""
        }
        val drive = http.mine { cloudDrive(CollectionRef(Platform.NETEASE, CollectionKind.CLOUD_DRIVE, "0", "云盘"), it) }
        assertEquals(350 to 2, drive.songs.size to page)
        assertEquals(1_000L, drive.songs.last().durationMs)
    }

    @Test
    fun everyFollowedArtistIsRead() = runTest {
        var page = 0
        val http = FakeHttp {
            page++
            """{"code":200,"hasMore":${page < 3},"data":[${(1..100).joinToString(",") { """{"id":${page * 1000 + it},"name":"歌手$it"}""" }}]}"""
        }
        assertEquals(300 to 3, http.mine { followedArtists(it) }.size to page)
    }

    @Test
    fun theSamePageAgainEndsTheList() = runTest {
        val http = FakeHttp { """{"code":200,"hasMore":true,"data":[{"id":1,"name":"歌手"}]}""" }
        assertEquals(1 to 2, http.mine { followedArtists(it) }.size to http.requests.size)
    }

    /** 读第二页之前又传了一首，第一页的最后一首会挪到第二页；不说有没有下一页时按总数算 */
    @Test
    fun overlappingCloudPagesDoNotRepeatSongs() = runTest {
        var page = 0
        val http = FakeHttp {
            val rows = if (++page == 1) 1..200 else 200..250
            """{"code":200,"count":251,"hasMore":null,"data":[${rows.joinToString(",") { """{"songId":$it,"songName":"歌$it","duration":61000,"simpleSong":{"id":$it,"name":null,"dt":0}}""" }}]}"""
        }
        val drive = http.mine { cloudDrive(CollectionRef(Platform.NETEASE, CollectionKind.CLOUD_DRIVE, "0", "云盘"), it) }
        assertEquals((1..250).map { "netease:$it" }, drive.songs.map { it.key })
        assertEquals(setOf(61_000L), drive.songs.map { it.durationMs }.toSet())
    }

    /** 中间一页除了重上的那首都没有名字，后面还有歌 */
    @Test
    fun aCloudPageWithNothingNewIsNotTheEnd() = runTest {
        var page = 0
        val http = FakeHttp {
            val rows = when (++page) {
                1 -> (1..3).map { """{"songId":$it,"songName":"歌$it"}""" }
                2 -> listOf("""{"songId":3,"songName":"歌3"}""", """{"songId":4}""", """{"songId":5}""")
                else -> listOf("""{"songId":6,"songName":"歌6"}""")
            }
            """{"code":200,"hasMore":${page < 3},"data":[${rows.joinToString(",")}]}"""
        }
        val drive = http.mine { cloudDrive(CollectionRef(Platform.NETEASE, CollectionKind.CLOUD_DRIVE, "0", "云盘"), it) }
        assertEquals(listOf("1", "2", "3", "6"), drive.songs.map { it.id })
    }

    /** 没有业务码就不知道做没做成 */
    @Test
    fun aWriteWithoutAnAnswerIsNotTakenForDone() = runTest {
        val transport = NeteaseTransport(FakeHttp { """{"message":"系统繁忙"}""" })
        transport.setCookies(mapOf("MUSIC_U" to "a", "__csrf" to "x"))
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { NeteaseApi(transport).setLiked("1", true) }.kind)
    }

    /** 在别的设备上已经点亮了，不算失败；取消时的 502 才是没取消成 */
    @Test
    fun aSongThatIsAlreadyLikedCountsAsLiked() = runTest {
        val transport = NeteaseTransport(FakeHttp { """{"code":502}""" })
        transport.setCookies(mapOf("MUSIC_U" to "a", "__csrf" to "x"))
        NeteaseApi(transport).setLiked("1", true)
        assertFailsWith<NeriException> { NeteaseApi(transport).setLiked("1", false) }
    }

    /** 读完第一页时换了账号 */
    @Test
    fun listsAreNeverMixedFromTwoAccounts() = runTest {
        suspend fun check(answer: String, read: suspend NeteaseLibrary.(session: Any) -> Unit) {
            var asked = 0
            lateinit var transport: NeteaseTransport
            transport = NeteaseTransport(object : HttpTransport {
                override suspend fun execute(request: HttpRequest): HttpResponse {
                    asked++
                    transport.setCookies(mapOf("MUSIC_U" to "b", "__csrf" to "y"))
                    return HttpResponse(200, emptyMap(), emptyMap(), answer.encodeToByteArray())
                }
            })
            transport.setCookies(mapOf("MUSIC_U" to "a", "__csrf" to "x"))
            val before = checkNotNull(transport.pin())
            assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { NeteaseLibrary(transport).read(before) }.kind)
            assertEquals(1, asked)
        }
        check("""{"code":200,"hasMore":true,"data":[{"songId":77,"songName":"甲录的歌"}]}""") {
            cloudDrive(CollectionRef(Platform.NETEASE, CollectionKind.CLOUD_DRIVE, "1", "云盘"), it)
        }
        check("""{"code":200,"data":{"mainCollectInfo":{"mineAllTabDto":{"dataList":[{"dataInfo":{"data":{"id":5,"name":"甲收藏的专辑"}}}]}}}}""") { savedAlbums(1, it) }
        check("""{"code":200,"hasMore":true,"data":[{"id":6,"name":"甲关注的歌手"}]}""") { followedArtists(it) }
    }

    @Test
    fun bilibiliCollectedListTellsSeasonsFromFolders() = runTest {
        val http = FakeHttp {
            """{"code":0,"data":{"count":2,"list":[
                {"id":3301,"title":"现场合集","cover":"http://i0.hdslb.com/a.jpg","media_count":12,"type":21,"mid":9,"upper":{"mid":9,"name":"UP"}},
                {"id":8802,"title":"别人的收藏","cover":"","media_count":3,"type":11,"upper":{"mid":5,"name":"另一位"}}]}}"""
        }
        val found = BiliCollections(BiliApi(http)).collected(1)
        assertEquals(listOf(CollectionKind.SEASON, CollectionKind.FAVORITE_FOLDER), found.map { it.kind })
        assertEquals(listOf("9", "5"), found.map { it.ownerId })
        assertEquals("https://i0.hdslb.com/a.jpg", found[0].coverUrl)
    }

    @Test
    fun watchLaterSkipsEpisodesAndCourses() = runTest {
        val http = FakeHttp { request ->
            if ("/toview/" in request.url) {
                """{"code":0,"data":{"count":2,"list":[
                    {"aid":1,"bvid":"BV1aa","title":"一首歌","pic":"//i0.hdslb.com/b.jpg","duration":200,"owner":{"mid":3,"name":"UP"}},
                    {"aid":2,"bvid":"BV1bb","title":"番剧第一集","duration":1400,"is_pgc":true}]}}"""
            } else {
                """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}"""
            }
        }
        val detail = BiliCollections(BiliApi(http)).detail(CollectionRef(Platform.BILIBILI, CollectionKind.WATCH_LATER, "3", "稍后再看"))
        assertEquals("BV1aa", detail.songs.single().id)
        assertEquals(200_000L, detail.songs.single().durationMs)
    }

    /** 最近加的一整页都是番剧，后面还有普通视频 */
    @Test
    fun watchLaterGoesOnAfterAPageOfEpisodes() = runTest {
        var page = 0
        val http = FakeHttp { request ->
            if ("/toview/" !in request.url) return@FakeHttp NAV
            page++
            val rows = (1..20).joinToString(",") { """{"aid":$it,"bvid":"BV${page}x$it","title":"第$it","duration":60,"is_pgc":${page == 1}}""" }
            """{"code":0,"data":{"count":40,"list":[$rows]}}"""
        }
        val detail = BiliCollections(BiliApi(http)).detail(CollectionRef(Platform.BILIBILI, CollectionKind.WATCH_LATER, "3", "稍后再看"))
        assertEquals(20 to 2, detail.songs.size to page)
    }

    private companion object {
        const val NAV = """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}"""
    }
}
