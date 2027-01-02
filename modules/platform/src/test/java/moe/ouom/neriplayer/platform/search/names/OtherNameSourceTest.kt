package moe.ouom.neriplayer.platform.search.names

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongDetails
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.platform.search.api.SearchApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OtherNameSourceTest {
    @Test
    fun `NetEase gives translated titles and aliases in old and new fields`() {
        val songs = parseNeteaseOtherNames(
            """{"result":{"songs":[
                {"id":7,"name":"Paper Boat","ar":[{"id":1,"name":"某人"},{"id":2,"name":"朋友"}],"tns":["纸船"," "],"alia":["主题曲"]},
                {"id":8,"name":"Kite","artists":[{"id":1,"name":"某人"}],"transNames":["风筝",null],"alias":["Drachen"]},
                {"id":9,"name":"Plain","ar":[]},{"id":0,"name":"No id"},{"id":10,"name":" "}
            ]}}"""
        )

        assertEquals(
            listOf(
                OtherNameCandidate("Paper Boat", "某人 / 朋友", listOf("纸船", "主题曲"), 7L),
                OtherNameCandidate("Kite", "某人", listOf("风筝", "Drachen"), 8L),
                OtherNameCandidate("Plain", "", emptyList(), 9L)
            ),
            songs
        )
        assertEquals(emptyList<OtherNameCandidate>(), parseNeteaseOtherNames("""{"result":{}}"""))
        assertEquals(emptyList<OtherNameCandidate>(), parseNeteaseOtherNames("{}"))
    }

    @Test
    fun `an alias that only names a version is no title, a stated translation always is`() {
        val song = parseNeteaseOtherNames(
            """{"result":{"songs":[{"id":7,"name":"Piano Man","tns":["现场"],"alia":["钢琴人","钢琴版","Live","Single Version","feat. 某人"]}]}}"""
        ).single()

        assertEquals(listOf("现场", "钢琴人"), song.otherNames)
    }

    @Test
    fun `clients without an account are only created when they are needed`() {
        val created = mutableListOf<String>()
        val netease = NeteaseOtherNameSource { created += "NetEase"; error("no network here") }
        val bilibili = BiliOtherNameSource { created += "Bilibili"; error("no network here") }
        assertEquals(emptyList<String>(), created)

        listOf(netease, bilibili).forEach { source -> assertThrows(IllegalStateException::class.java) { runBlocking { source.search("纸船") } } }
        assertEquals(listOf("NetEase", "Bilibili"), created)
    }

    @Test
    fun `QQ Music hands on the titles it found without the versions`() {
        val api = object : SearchApi {
            override suspend fun search(keyword: String, page: Int) = listOf(
                SongSearchInfo(keyword, "Paper Boat", "某人", "3:00", MusicPlatform.QQ_MUSIC, null, null, otherNames = listOf("纸船", "完整版", "Live"))
            )

            override suspend fun getSongInfo(id: String): SongDetails = error("not needed")
        }

        assertEquals(listOf(OtherNameCandidate("Paper Boat", "某人", listOf("纸船"))), runBlocking { QQMusicOtherNameSource(api).search("纸船") })
    }
}
