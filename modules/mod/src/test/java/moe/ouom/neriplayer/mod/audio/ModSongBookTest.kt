package moe.ouom.neriplayer.mod.audio

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModSongBookTest {
    private val rebuilt = mutableListOf<ListenTogetherTrack>()
    private val book = ModSongBook { track ->
        rebuilt += track
        song(1_000L + rebuilt.size, track.name)
    }
    private val mod = ModManifestParser.parse(neri("", "permission source", "permission network api.example.com"))
        .let { InstalledMod(it, "", enabled = true, grants = it.permissions.toSet()) }

    private fun song(id: Long, name: String, media: String? = null) = SongItem(id, name, "a", "Netease", 0, 1_000, null, media)
    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)
    private fun find(vararg values: JsonElement, others: List<SongItem> = emptyList()) = runBlocking { book.find(mod, values.toList()) { others } }

    @Test
    fun aSongTheModWasGivenComesBackAsItself() {
        val local = song(7, "录音", "content://media/7")
        val described = book.describe(local)
        assertTrue("content" !in described.toString())
        assertSame(local, find(described).single())
        assertTrue("nothing had to be rebuilt", rebuilt.isEmpty())
    }

    /** 别的模组看过的歌也记在这里，只写编号的拿不到用户改过的名字 */
    @Test
    fun aSongIsOnlyGivenToWhoKnowsAllOfIt() {
        val renamed = song(5, "我起的名字").copy(customArtist = "谁")
        val described = book.describe(renamed)
        fun given(value: JsonElement) = book.given(mod, value.jsonObject)
        assertSame(renamed, given(described))
        assertSame(renamed, given(JsonObject(described + ("mine" to json("1")))))
        val guessed = checkNotNull(given(JsonObject(described + ("title" to json(""""猜的"""")))))
        assertEquals("猜的", guessed.name)
        assertEquals("猜的", rebuilt.single().name)
        assertNull(given(json("""{"source":"local","id":"7"}""")))
        assertEquals("自己的", given(json("""{"id":"x","title":"自己的"}"""))?.name)
    }

    @Test
    fun aSongFromAnEarlierStartIsLookedUpAgain() {
        val local = song(7, "录音", "content://media/7")
        val described = ModSongs.describe(local)
        assertEquals(emptyList<SongItem>(), find(described))
        assertEquals(listOf(local), find(described, json(""""text""""), others = listOf(song(8, "另一首", "content://media/8"), local)))
    }

    @Test
    fun videosMayBeNamedByTheirBvNumber() {
        find(json("""{"source":"bilibili","id":"BV1xx411c7mD","title":"甲"}"""), json("""{"source":"bilibili","id":"BV1xx","title":"乙"}"""))
        assertEquals("BV1xx411c7mD", rebuilt.single().audioId)
    }

    @Test
    fun platformSongsAreRebuiltFromTheirNumber() {
        find(
            json("""{"source":"netease","id":"5","title":"甲","artist":["a","b"],"coverUrl":"https://p1.music.126.net/a.jpg"}"""),
            json("""{"source":"bilibili","id":"9","partId":"2","title":"乙","coverUrl":"https://evil.example.org/a.jpg"}"""),
            json("""{"source":"youtube","id":"dQw4w9WgXcQ","title":"丙","coverUrl":"https://api.example.com/a.jpg"}""")
        )
        val (netease, bilibili, youtube) = rebuilt
        assertEquals("a / b" to "https://p1.music.126.net/a.jpg", netease.artist to netease.coverUrl)
        assertEquals("2", bilibili.subAudioId)
        assertNull("a cover may not tell a stranger what is played", bilibili.coverUrl)
        assertTrue(youtube.coverUrl.orEmpty().startsWith("https://api.example.com/a.jpg"))
    }

    @Test
    fun onlyThePicturesOfAPlatformAreExemptFromTheHostList() {
        fun cover(source: String, url: String): String? {
            rebuilt.clear()
            find(json("""{"source":"$source","id":"${if (source == "youtube") "dQw4w9WgXcQ" else "5"}","title":"甲","coverUrl":"$url"}"""))
            return rebuilt.single().coverUrl
        }
        for ((source, url) in listOf(
            "netease" to "http://p2.music.126.net/a.jpg", "bilibili" to "https://i0.hdslb.com/bfs/a.jpg",
            "youtube" to "https://i.ytimg.com/vi/a/b.jpg", "youtube" to "https://lh3.googleusercontent.com/a", "youtube" to "https://yt3.ggpht.com/a"
        )) assertEquals(url, cover(source, url))
        for ((source, url) in listOf(
            "netease" to "https://p1.music.126.net:8443/a.jpg", "netease" to "https://me@p1.music.126.net/a.jpg",
            "netease" to "https://p1.music.126.net.evil.example/a.jpg", "netease" to "https://a.b.music.126.net/a.jpg",
            // 谁都能在 Google Cloud 上租到这样的主机
            "youtube" to "https://1.2.0.192.bc.googleusercontent.com/a", "youtube" to "https://script.googleusercontent.com/a",
            "youtube" to "https://googleusercontent.com/a"
        )) assertNull(url, cover(source, url))
    }

    @Test
    fun aTitleWrittenByAScriptIsNotTakenForTheRealOne() {
        val made = find(json("""{"source":"netease","id":"5","title":"假名"}""")).single()
        // 播放它或者搜到它时，应用都会再交出去一次
        val described = book.describe(made)
        find(described)
        assertEquals("it is rebuilt again instead of being remembered", 2, rebuilt.size)
        val real = made.copy(name = "真名")
        book.describe(real)
        assertSame(real, find(described).single())
    }

    @Test
    fun nonsenseIsNotASong() {
        for (text in listOf(
            """{"source":"netease","id":"5; drop"}""", """{"source":"netease","id":"5","title":" "}""", """{"source":"netease","id":"5"}""",
            """{"source":"youtube","id":"../x","title":"a"}""", """{"source":"local","id":"/data/a","title":"a"}""", """{"source":"other.mod","id":"1","title":"a"}"""
        )) assertEquals(text, emptyList<SongItem>(), find(json(text)))
        assertTrue(rebuilt.isEmpty())
    }

    @Test
    fun songsOfTheModItselfNeedNoSource() {
        val songs = find(json("""{"id":"1","title":"甲"}"""), json("""{"source":"$ID","id":"2","title":"乙"}"""))
        assertEquals(listOf("甲", "乙"), songs.map { it.name })
        assertEquals(listOf(ID, ID), songs.map(ModSongs::sourceOf))
    }
}
