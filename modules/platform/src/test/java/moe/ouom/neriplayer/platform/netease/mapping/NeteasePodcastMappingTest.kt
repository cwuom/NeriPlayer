package moe.ouom.neriplayer.platform.netease.mapping

import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals("Night Harbour", song.artist)
        assertEquals("https://p1.example.test/501.jpg?param=300y300", song.coverUrl)
        assertEquals("https://p1.example.test/501.jpg?param=1024y1024", song.originalCoverUrl)
    }
}
