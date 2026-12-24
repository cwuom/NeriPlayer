package moe.ouom.neriplayer.mod.trace

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModRefusedException
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceListTest {
    private var nextId = 1L

    private fun TraceList.put(entry: TraceEntry) = add(entry) { nextId++ }

    private fun entry(name: String, time: Long, subject: String? = null, result: TraceResult = TraceResult.Done, kind: TraceKind = TraceKind.Request) =
        TraceEntry(kind, name, subject = subject, result = result, since = time, until = time, micros = 10L)

    @Test
    fun theSameThingAgainOnlyAddsToItsCounter() {
        val list = TraceList(200)
        repeat(3) { list.put(entry("http.fetch", it * 1_000L, "a.com").copy(items = 2)) }
        list.put(entry("http.fetch", 3_000L, "b.com"))
        list.put(entry("http.fetch", 3_500L, "a.com", TraceResult.Failed))
        list.put(entry("http.fetch", 4_000L, "a.com"))
        val (first, other, failed) = list.toList()
        assertEquals(3, list.toList().size)
        assertEquals(4 to 6, first.count to first.items)
        assertEquals(listOf(40L, 0L, 4_000L), listOf(first.micros, first.since, first.until))
        assertEquals("b.com" to TraceResult.Failed, other.subject to failed.result)
        assertEquals("one id each", 3, list.toList().map(TraceEntry::id).distinct().size)
    }

    @Test
    fun aPauseStartsANewEntryUnlessItHappensAllTheTime() {
        val rare = TraceList(200)
        rare.put(entry("player.pause", 0L))
        rare.put(entry("player.pause", 61_000L))
        assertEquals(2, rare.toList().size)

        // 逐字歌词：一整晚也只有一条，间奏里停一两分钟也不断开
        val words = TraceList(200)
        repeat(50_000) { words.put(entry("lyrics.word", it * 200L + it / 1_000 * 120_000L, kind = TraceKind.Event)) }
        assertEquals(50_000, words.toList().single().count)
    }

    @Test
    fun itNeverGrowsPastItsLimitAndForgetsTheOldest() {
        val list = TraceList(200)
        repeat(1_000) { list.put(entry("http.fetch", it * 100_000L, "host$it")) }
        assertEquals(200, list.toList().size)
        assertEquals("host800", list.toList().first().subject)
    }

    /** 反复碰壁或者换着网站连，都不能把改过歌单的那一条冲掉 */
    @Test
    fun floodsCannotWashAwayAChange() {
        val list = TraceList(60, TraceList::crowded)
        list.put(entry("library.remove", 0L, "我的歌单"))
        repeat(500) { list.put(entry("http.fetch", it * 100_000L, "refused$it", TraceResult.Refused)) }
        repeat(500) { list.put(entry("host", it * 100_000L, "new$it", kind = TraceKind.Host)) }
        val kept = list.toList()
        assertEquals(60, kept.size)
        assertEquals("我的歌单", kept.first().subject)
        assertTrue(kept.any { it.result == TraceResult.Refused } && kept.any { it.kind == TraceKind.Host })
    }

    @Test
    fun onlyNamesAndCountsAreReadFromWhatIsPassed() {
        val value = buildJsonObject {
            put("url", "https://me:pw@api.example.com:8443/login/secret?token=secret#secret")
            putJsonObject("headers") { put("Authorization", "secret") }
            put("body", "password=secret")
            put("title", "secret")
            put("query", "secret")
            put("text", "secret")
            put("key", "secret")
            put("value", "secret")
            putJsonObject("values") { put("password", "secret") }
        }
        for (name in listOf("http.fetch", "storage.set", "ui.dialog", "ui.copy", "future.thing")) {
            val entry = TraceSubject.read(TraceKind.Request, name, value, ModPermission.Network)
            assertEquals("api.example.com:8443", entry.subject)
            assertFalse(entry.toString(), "secret" in entry.toString() || "pw" in entry.toString())
        }
        assertNull(TraceSubject.read(TraceKind.Request, "http.fetch", buildJsonObject { put("url", "secret") }, null).subject)
        assertNull(TraceSubject.read(TraceKind.Request, "storage.get", JsonPrimitive("secret"), null).subject)
    }

    @Test
    fun songsPlaylistsAndSwitchesAreNamed() {
        val song = buildJsonObject { put("title", "晴天") }
        val liked = TraceSubject.read(TraceKind.Request, "platform.setLiked", buildJsonObject {
            put("platform", "netease"); put("song", song); put("liked", false)
        }, ModPermission.PlatformWrite)
        assertEquals(listOf("晴天", "netease", false), listOf(liked.subject, liked.place, liked.on))
        val made = TraceSubject.read(TraceKind.Request, "library.create", buildJsonObject {
            put("title", "新歌单"); putJsonArray("songs") { add(song); add(song) }
        }, ModPermission.LibraryWrite)
        assertEquals("新歌单" to 2, made.subject to made.items)
        assertTrue(made.lasting && liked.lasting)
        // 逐字歌词带着歌名也不记，不然每首歌都是单独一条
        assertNull(TraceSubject.read(TraceKind.Event, "lyrics.word", buildJsonObject { put("song", song) }, null).subject)
        val playlists = JsonArray(listOf(buildJsonObject { put("id", "5"); put("title", "常听") }, JsonNull))
        val netease = buildJsonObject { put("platform", "netease") }
        assertEquals(mapOf(TracePlaylist("5", "netease") to "常听"), TraceSubject.titlesIn("platform.playlists", netease, playlists))
        assertEquals(mapOf(TracePlaylist("5") to "常听"), TraceSubject.titlesIn("library.playlists", JsonNull, playlists))
    }

    /** 编号相同的两个歌单不是同一个。脚本多写或少写一个平台，都不能让本地歌单看起来像平台的 */
    @Test
    fun aPlaylistBelongsToWhereTheOperationLooksForIt() {
        val both = buildJsonObject { put("id", "2"); put("platform", "netease") }
        val id = buildJsonObject { put("id", "2") }
        assertEquals(TracePlaylist("2", "netease"), TraceSubject.playlist("platform.songs", both))
        assertEquals(TracePlaylist("2"), TraceSubject.playlist("library.songs", both))
        assertEquals("a saved one is on the platform", TracePlaylist("2", "netease"), TraceSubject.playlist("library.unsave", both))
        assertNull(TraceSubject.playlist("platform.songs", id))
        assertNull(TraceSubject.playlist("downloads.start", id))
        assertNull(TraceSubject.playlist("library.playlists", JsonNull))
        assertEquals(emptyMap<TracePlaylist, String>(), TraceSubject.titlesIn("platform.create", buildJsonObject { put("title", "x") }, JsonPrimitive("7")))
        val renamed = buildJsonObject { put("id", "2"); put("platform", "netease"); put("title", "asked") }
        assertEquals(mapOf(TracePlaylist("2") to "given"), TraceSubject.titlesIn("library.rename", renamed, JsonPrimitive("given")))
        assertEquals("a platform does not answer", mapOf(TracePlaylist("2", "netease") to "asked"), TraceSubject.titlesIn("platform.rename", renamed, JsonNull))
        assertEquals(emptyMap<TracePlaylist, String>(), TraceSubject.titlesIn("library.rename", JsonNull, JsonNull))
    }

    @Test
    fun errorsNeverQuoteWhatWasPassed() {
        assertEquals("invalid url: …", TraceProblem.plain("invalid url: https://a.com/?token=secret"))
        assertEquals("bad … end", TraceProblem.plain("bad ${"x".repeat(33)} end\nsecond line"))
        assertEquals("unknown repeat mode: loop", TraceProblem.plain("unknown repeat mode: loop"))
        assertEquals("@script:12", TraceProblem.of(ModCallException("secret", at = ScriptPosition("mod.js", 12))))
        assertEquals("@script:lib/api.js:3", TraceProblem.of(ModCallException("secret", at = ScriptPosition("lib/api.js", 3))))
        assertEquals("@script", TraceProblem.of(ModCallException("secret")))
        assertEquals("@arguments", TraceProblem.of(IllegalArgumentException("Unexpected char in Authorization value: secret")))
        assertEquals("@timeout", TraceProblem.of(java.net.SocketTimeoutException("secret")))
        assertEquals("@host", TraceProblem.of(java.net.UnknownHostException("secret")))
        assertEquals("@connect", TraceProblem.of(java.net.ConnectException("secret")))
        assertEquals("@secure", TraceProblem.of(javax.net.ssl.SSLHandshakeException("secret")))
        assertNull(TraceProblem.of(ModDeniedException(ModPermission.Network, "secret")))
        assertEquals("@status:404" to null, TraceProblem.ofStatus(404) to TraceProblem.ofStatus(200))
        assertEquals("@unasked" to "@declined", TraceProblem.of(ModRefusedException("no")) to TraceProblem.of(ModRefusedException("no", byUser = true)))
        assertEquals(TraceResult.Refused, TraceProblem.resultOf(ModRefusedException("no")))
        assertEquals(TraceResult.Failed, TraceProblem.resultOf(IOException("no")))
    }

    @Test
    fun permissionsDecideTheGroupSoNewOnesNeedNoCode() {
        fun group(permission: String?) = TraceEntry(TraceKind.Request, "x", permission = permission).group
        assertEquals(TraceGroup.Network, group("network.lan"))
        assertEquals(TraceGroup.Data, group("history.read"))
        assertEquals(TraceGroup.Data, group("storage"))
        assertEquals(TraceGroup.Screen, group("ui.vibrate"))
        assertEquals(TraceGroup.Change, group("player.volume"))
        assertEquals(TraceGroup.Data, group(null))
        assertEquals(TraceGroup.Called, TraceEntry(TraceKind.Call, "menu.x", permission = "ui.menu").group)
    }
}
