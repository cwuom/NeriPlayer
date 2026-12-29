package moe.ouom.neriplayer.platform.netease.mapping

import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.netease.podcast.NETEASE_PODCAST_ALBUM_ID
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.netease.podcast.isPodcastEpisode
import moe.ouom.neriplayer.data.model.netease.podcast.neteasePodcastNameOrNull
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteasePodcastMappingTest {
    private val radio = """{
        "id": 11, "name": " Night Harbour ", "picUrl": "http://p1.example.test/11.jpg", "desc": null, "rcmdText": "Stories from the pier",
        "category": "Stories", "programCount": 42, "subCount": 12345, "subed": true, "dj": {"nickname": "Harbour Radio"}
    }"""

    @Test
    fun `radios carry everything the lists show`() {
        assertEquals(
            NeteasePodcastRadio(
                id = 11L, name = "Night Harbour", coverUrl = "https://p1.example.test/11.jpg?param=600y600", creatorName = "Harbour Radio",
                description = "Stories from the pier", category = "Stories", programCount = 42, subCount = 12345L, subscribed = true
            ),
            NeteasePodcastMapping.radioDetail("""{"code":200,"djRadio":$radio}""")
        )
    }

    @Test
    fun `a radio without an id or a name is left out`() {
        val page = NeteasePodcastMapping.radios("""{"code":200,"hasMore":true,"djRadios":[{"id":1},{"name":"No id"},$radio]}""")
        assertEquals(listOf(11L), page.items.map { it.id })
        assertTrue(page.hasMore)
    }

    /** 两个热门接口在 2026-12-26 的真实响应，只删掉了用不到的字段 */
    @Test
    fun `popular lists with and without a category are read the same way`() {
        val everything = NeteasePodcastMapping.radios(
            """{"djRadios":[
                {"id":792544462,"name":"四只烤翅","picUrl":"https://p1.music.126.net/Dk8SWIUBmiiutKNK3rXRYw==/109951163773467863.jpg",
                 "programCount":33,"subCount":243114,"createTime":1546664883212,"categoryId":2001,"category":"创作翻唱",
                 "rcmdtext":"四合院现场，粗粝而动人","radioFeeType":0,"dj":{"nickname":"四十只烤翅"},"copywriter":"四合院现场，粗粝而动人"},
                {"id":793071394,"name":"你们的好朋友大雨","picUrl":"https://p1.music.126.net/rgL9XEPB_ePBKFwZMAoNKg==/109951164187432443.jpg",
                 "programCount":2,"subCount":76364,"createTime":1554302706121,"categoryId":2001,"category":"创作翻唱",
                 "rcmdtext":null,"radioFeeType":0,"dj":{"nickname":"你们的好朋友大雨"},"copywriter":null}
            ],"hasMore":true,"code":200}"""
        )
        assertEquals(
            listOf(
                NeteasePodcastRadio(
                    id = 792544462L, name = "四只烤翅", creatorName = "四十只烤翅", description = "四合院现场，粗粝而动人", category = "创作翻唱",
                    coverUrl = "https://p1.music.126.net/Dk8SWIUBmiiutKNK3rXRYw==/109951163773467863.jpg?param=600y600",
                    programCount = 33, subCount = 243114L
                ),
                NeteasePodcastRadio(
                    id = 793071394L, name = "你们的好朋友大雨", creatorName = "你们的好朋友大雨", category = "创作翻唱",
                    coverUrl = "https://p1.music.126.net/rgL9XEPB_ePBKFwZMAoNKg==/109951164187432443.jpg?param=600y600",
                    programCount = 2, subCount = 76364L
                )
            ),
            everything.items
        )
        assertTrue(everything.hasMore)

        val category = NeteasePodcastMapping.radios(
            """{"djRadios":[{"dj":{"nickname":"伴听FM"},"category":"情感","secondCategory":"情感故事","name":"伴听FM","id":526564706,
                "desc":"陪伴是最长情的告白","picUrl":"https://p1.music.126.net/sSpZjsg1OB6xpWHTeuKD0g==/109951163111710046.jpg",
                "subCount":15192,"categoryId":3,"programCount":18,"rcmdtext":"用小半的我筑温暖的你"}],"hasMore":true,"count":1000,"code":200}"""
        )
        assertEquals(listOf(526564706L to "陪伴是最长情的告白"), category.items.map { it.id to it.description })
        assertTrue(category.hasMore)
    }

    /** 不分类的热门没有总数，翻过头以后只有 hasMore 能说明到底了 */
    @Test
    fun `the popular list ends when the server says so`() {
        val end = NeteasePodcastMapping.radios("""{"djRadios":[],"hasMore":false,"code":200}""", offset = 5000)
        assertEquals(emptyList<Any>(), end.items)
        assertFalse(end.hasMore)
        assertEquals(
            400,
            assertThrows(NeteaseApiException::class.java) { NeteasePodcastMapping.radios("""{"code":400,"msg":"参数错误","data":null}""") }.code
        )
    }

    @Test
    fun `search results are nested and an empty one has no list`() {
        val found = NeteasePodcastMapping.radios("""{"code":200,"result":{"djRadios":[$radio],"djRadiosCount":31}}""", offset = 0)
        assertEquals(1, found.items.size)
        assertTrue(found.hasMore)
        assertFalse(NeteasePodcastMapping.radios("""{"code":200,"result":{"djRadios":[$radio],"djRadiosCount":31}}""", offset = 30).hasMore)
        assertEquals(emptyList<Any>(), NeteasePodcastMapping.radios("""{"code":200,"result":{}}""").items)
    }

    @Test
    fun `a rejected request is an error and not an empty list`() {
        assertEquals(405, assertThrows(NeteaseApiException::class.java) { NeteasePodcastMapping.radios("""{"code":405}""") }.code)
        assertThrows(NeteaseRiskControlException::class.java) { NeteasePodcastMapping.categories("""{"code":-462}""") }
        assertThrows(NeteaseApiException::class.java) { NeteasePodcastMapping.requireSuccess("""{"code":301}""") }
        NeteasePodcastMapping.requireSuccess("""{"code":200}""")
    }

    @Test
    fun `a response without its list is an error`() {
        assertThrows(JSONException::class.java) { NeteasePodcastMapping.radios("""{"code":200}""") }
        assertThrows(JSONException::class.java) { NeteasePodcastMapping.programs("""{"code":200}""") }
        assertThrows(JSONException::class.java) { NeteasePodcastMapping.radioDetail("""{"code":200,"djRadio":null}""") }
    }

    @Test
    fun `categories need an id and a name`() {
        assertEquals(
            listOf(NeteasePodcastCategory(3L, "Stories")),
            NeteasePodcastMapping.categories("""{"code":200,"categories":[{"id":3,"name":"Stories"},{"id":4},{"name":"No id"}]}""")
        )
    }

    @Test
    fun `an episode plays through its main song and keeps the time in milliseconds`() {
        val page = NeteasePodcastMapping.programs(
            """{"code":200,"count":120,"more":true,"programs":[
                {"id":501,"name":"The first ferry","duration":1800000,"createTime":1766620800000,"listenerCount":987,
                 "coverUrl":"http://p1.example.test/501.jpg","mainSong":{"id":9001,"name":"9001"},"radio":{"name":"Night Harbour"}},
                {"id":502,"name":"No audio yet","mainSong":null}
            ]}"""
        )
        assertTrue(page.hasMore)
        assertEquals(
            listOf(
                NeteasePodcastProgram(
                    id = 501L, songId = 9001L, name = "The first ferry", radioName = "Night Harbour", coverUrl = "https://p1.example.test/501.jpg",
                    durationMs = 1_800_000L, publishTimeMs = 1_766_620_800_000L, listenerCount = 987L
                )
            ),
            page.items
        )
    }

    @Test
    fun `an episode needs an id and a name and can take the name from its song`() {
        val page = NeteasePodcastMapping.programs(
            """{"code":200,"programs":[{"name":"No id","mainTrackId":3},{"id":503,"mainTrackId":4},{"id":504,"mainSong":{"id":9004,"name":"From the song"}}]}"""
        )
        assertEquals(listOf(504L to "From the song"), page.items.map { it.id to it.name })
    }

    @Test
    fun `without a flag the total decides whether there is another page`() {
        fun more(offset: Int) = NeteasePodcastMapping.programs(
            """{"code":200,"count":101,"programs":[{"id":1,"name":"A","mainTrackId":2,"dj":{"nickname":"Host"}}]}""", offset
        )
        assertTrue(more(0).hasMore)
        assertFalse(more(100).hasMore)
        assertEquals("the host stands in for a missing show name", "Host", more(0).items.single().radioName)
    }

    @Test
    fun `found episodes are wrapped in resources`() {
        val page = NeteasePodcastMapping.searchedPrograms(
            """{"code":200,"data":{"hasMore":true,"resources":[
                {"baseInfo":{"id":501,"name":"The first ferry","mainSong":{"id":9001,"duration":60000}}},{"baseInfo":null}
            ]}}"""
        )
        assertEquals(listOf(9001L to 60_000L), page.items.map { it.songId to it.durationMs })
        assertTrue(page.hasMore)
        assertEquals(emptyList<Any>(), NeteasePodcastMapping.searchedPrograms("""{"code":200}""").items)
    }

    @Test
    fun `an episode becomes a normal netease song`() {
        val song = NeteasePodcastProgram(
            id = 501L, songId = 9001L, name = "The first ferry", radioName = "Night Harbour",
            coverUrl = "https://p1.example.test/501.jpg", durationMs = 1_800_000L
        ).toSongItem()
        assertEquals(9001L, song.id)
        assertEquals("9001", song.audioId)
        assertEquals(ListenTogetherChannels.NETEASE, song.channelId)
        assertEquals(SongSourceTags.NETEASE + "Night Harbour", song.album)
        assertEquals(NETEASE_PODCAST_ALBUM_ID, song.albumId)
        assertEquals("Night Harbour", song.artist)
        assertEquals("https://p1.example.test/501.jpg?param=300y300", song.coverUrl)
        assertEquals("https://p1.example.test/501.jpg?param=1024y1024", song.originalCoverUrl)
        assertTrue(song.isPodcastEpisode())
    }

    @Test
    fun `a short episode without a radio name is still a podcast episode`() {
        val song = NeteasePodcastProgram(id = 502L, songId = 9002L, name = "Anonymous", radioName = "").toSongItem()

        assertEquals(NETEASE_PODCAST_ALBUM_ID, song.albumId)
        assertNull(song.neteasePodcastNameOrNull())
        assertTrue(song.isPodcastEpisode())
        assertTrue("the album tag still carries it when the channel is missing", song.copy(channelId = null).isPodcastEpisode())
        assertFalse("another platform is not a podcast", song.copy(channelId = "bilibili").isPodcastEpisode())
    }

    @Test
    fun `an episode is recognised after it was saved as a song`() {
        val episode = NeteasePodcastProgram(id = 501L, songId = 9001L, name = "The first ferry", radioName = "Night Harbour").toSongItem()
        assertEquals("Night Harbour", episode.neteasePodcastNameOrNull())
        assertEquals("renamed by hand", "Night Harbour", episode.copy(artist = "Me", originalArtist = "Night Harbour").neteasePodcastNameOrNull())

        assertNull("a song from an album", episode.copy(albumId = 5L).neteasePodcastNameOrNull())
        assertNull("an uploaded song without an album", episode.copy(artist = "Somebody").neteasePodcastNameOrNull())
        assertNull("no show name", episode.copy(artist = "", album = SongSourceTags.NETEASE).neteasePodcastNameOrNull())
        assertEquals("Night Harbour", episode.copy(channelId = null).neteasePodcastNameOrNull())
        assertTrue(episode.copy(artist = "", album = SongSourceTags.NETEASE).isPodcastEpisode())
        assertEquals("a file that lost the tag", "Night Harbour", episode.copy(album = "Night Harbour").neteasePodcastNameOrNull())
        assertNull(
            "a self titled album", episode.copy(neteaseArtists = listOf(NeteaseArtistSummary(6452L, "Night Harbour"))).neteasePodcastNameOrNull()
        )
        val sameAsTag = "${SongSourceTags.NETEASE} FM"
        assertEquals(sameAsTag, episode.copy(artist = sameAsTag, album = sameAsTag).neteasePodcastNameOrNull())
        assertEquals(sameAsTag, episode.copy(artist = sameAsTag, album = SongSourceTags.NETEASE + sameAsTag).neteasePodcastNameOrNull())
        assertNull("nothing says where it is from", episode.copy(channelId = null, album = "Night Harbour").neteasePodcastNameOrNull())
        assertNull("another platform", episode.copy(channelId = "bilibili").neteasePodcastNameOrNull())
    }

    /** 2026-12-27 的真实响应：《星の海》那一期的歌曲详情没有名字，普通歌曲的 djId 是 0 */
    @Test
    fun `the host is only there for episodes`() {
        assertEquals(NeteasePodcastHost(303967572L), NeteasePodcastMapping.songHost("""{"songs":[{"name":"","id":1845046529,"al":{"id":0,"name":""},"djId":303967572}],"code":200}""", 1845046529L))
        assertEquals(NeteasePodcastHost(0L), NeteasePodcastMapping.songHost("""{"songs":[{"id":186016,"djId":0}],"code":200}""", 186016L))
        assertEquals(
            NeteasePodcastHost(40274998L, episodeNumber = 3108),
            NeteasePodcastMapping.songHost("""{"songs":[{"id":5,"djId":40274998,"al":{"id":0,"name":"[DJ节目]用户40274998的DJ节目 第3108期"}}],"code":200}""", 5L)
        )
        assertNull("not in the answer", NeteasePodcastMapping.songHost("""{"songs":[],"code":200}""", 186016L))
        assertNull("another song", NeteasePodcastMapping.songHost("""{"songs":[{"id":1,"djId":0}],"code":200}""", 186016L))
        assertNull("said nothing", NeteasePodcastMapping.songHost("""{"songs":[{"id":186016,"djId":null}],"code":200}""", 186016L))
        assertNull("not said", NeteasePodcastMapping.songHost("""{"songs":[{"id":186016}],"code":200}""", 186016L))
        assertThrows(NeteaseApiException::class.java) { NeteasePodcastMapping.songHost("""{"code":406}""", 186016L) }
    }
}
