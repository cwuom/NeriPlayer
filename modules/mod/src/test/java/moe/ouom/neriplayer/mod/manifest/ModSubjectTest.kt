package moe.ouom.neriplayer.mod.manifest

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.audio.ModSongs
import org.junit.Assert.assertEquals
import org.junit.Test

class ModSubjectTest {
    private val book = ModSongBook { error("no song is described here") }

    private fun described(subject: ModSubject.Collection): Map<String, String> =
        (subject.describe(book) as JsonObject).mapValues { it.value.jsonPrimitive.content }

    @Test
    fun onlyWhatIsKnownIsHandedOver() {
        val plain = ModSubject.Collection(ModSubject.ARTIST, "netease", "7", "Someone", creator = " ")
        assertEquals(mapOf("platform" to "netease", "kind" to "artist", "id" to "7", "title" to "Someone"), described(plain))
        val full = plain.copy(kind = ModSubject.PLAYLIST, coverUrl = "https://p1.music.126.net/a.jpg", creator = "me", songCount = 0)
        val more = mapOf("kind" to "playlist", "coverUrl" to "https://p1.music.126.net/a.jpg", "creator" to "me", "songCount" to "0")
        assertEquals(described(plain) + more, described(full))
    }

    /** 自建服务器的封面地址里带着登录信息，本地文件的地址说得出用户把歌放在哪里 */
    @Test
    fun privateCoversStayInTheApp() {
        val album = ModSubject.Collection(ModSubject.ALBUM, "local", "3", "Blue")
        for (cover in listOf("file:///sdcard/a.jpg", "content://media/3")) assertEquals(described(album), described(album.copy(coverUrl = cover)))
        val server = album.copy(platform = ModSongs.SOURCE_SERVER)
        assertEquals(described(server), described(server.copy(coverUrl = "https://music.example.org/rest/getCoverArt?u=me&t=token&s=salt")))
    }
}
