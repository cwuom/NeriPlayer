package moe.ouom.neriplayer.platform.search.api.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.QQMusicSongKeys
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QQMusicSearchParsingTest {

    @Test
    fun `json parser accepts bom and jsonp wrappers`() {
        assertEquals(0, parseQQMusicJson("\uFEFF {\"code\":0}").getInt("code"))
        assertEquals(1, parseQQMusicJson("MusicJsonCallback({\"code\":1});").getInt("code"))
        assertEquals(2, parseQQMusicJson("callback ( {\"code\":2} )").getInt("code"))
    }

    @Test
    fun `json parser rejects portal pages and broken payloads`() {
        listOf("<html>login</html>", "", "{\"code\":", "callback(<b>)").forEach { text ->
            assertThrows(text, QQMusicResponseException::class.java) { parseQQMusicJson(text) }
        }
    }

    @Test
    fun `legacy parser reports business errors instead of empty results`() {
        val failure = assertThrows(QQMusicResponseException::class.java) {
            parseQQMusicLegacySearchSongs(JSONObject("""{"code":0,"subcode":4000,"msg":"check privacy error!"}"""))
        }

        assertTrue(failure.message!!.contains("subcode=4000"))
        assertTrue(failure.message!!.contains("check privacy error!"))
        assertTrue(parseQQMusicLegacySearchSongs(JSONObject("""{"code":0,"data":{"song":{"list":[]}}}""")).isEmpty())
        listOf(
            """{}""",
            """{"code":null}""",
            """{"code":0,"data":null}""",
            """{"code":0,"data":{"song":{}}}""",
            """{"code":0,"data":{"song":{"list":{}}}}"""
        ).forEach { raw ->
            assertThrows(raw, QQMusicResponseException::class.java) { parseQQMusicLegacySearchSongs(JSONObject(raw)) }
        }
    }

    @Test
    fun `musicu parser keeps the translated titles`() {
        fun namesOf(fields: String) = parseQQMusicuSearchSongs(
            JSONObject("""{"code":0,"req":{"code":0,"data":{"body":{"item_song":[{"mid":"m","name":"Paper Boat",$fields}]}}}}""")
        ).single().otherNames

        assertEquals(listOf("纸船"), namesOf(""""title":"Paper Boat (纸船)","desc":"译名: <em>纸船</em>""""))
        assertEquals(listOf("纸船", "小纸船"), namesOf(""""title":"Paper Boat","desc":"动画片尾曲|译名: 纸船、小纸船|热门""""))
        assertEquals(listOf("纸船", "Live"), namesOf(""""title":"Paper Boat (纸船) (Live)","desc":"""""))
        assertEquals(emptyList<String>(), namesOf(""""title":"Paper Boat","desc":null"""))
    }

    @Test
    fun `musicu parser accepts the nested song list and requires a body`() {
        val nested = JSONObject(
            """{"code":0,"req":{"code":0,"data":{"body":{"song":{"list":[{"mid":"m","name":"N &lt;Live&gt;"}]}}}}}"""
        )

        assertEquals(
            listOf(SongSearchInfo("m", "N <Live>", "", "0:00", MusicPlatform.QQ_MUSIC, null, null)),
            parseQQMusicuSearchSongs(nested)
        )
        assertTrue(
            parseQQMusicuSearchSongs(JSONObject("""{"code":0,"req":{"code":0,"data":{"body":{"item_song":[]}}}}""")).isEmpty()
        )
        listOf(
            """{"code":2000}""",
            """{"code":0}""",
            """{"code":0,"req":{"code":0,"data":{}}}""",
            """{"code":0,"req":{"code":0,"data":{"body":{}}}}""",
            """{"code":0,"req":{"code":0,"data":{"body":{"song":{}}}}}""",
            """{"code":0,"req":{"code":0,"data":{"body":{"item_song":{}}}}}"""
        ).forEach { raw ->
            assertThrows(raw, QQMusicResponseException::class.java) { parseQQMusicuSearchSongs(JSONObject(raw)) }
        }
    }

    @Test
    fun `both answer shapes keep the ids that other services ask for`() {
        val keys = QQMusicSongKeys(97773, "file", "album")
        val current = JSONObject(
            """{"code":0,"req":{"code":0,"data":{"body":{"item_song":[{"id":97773,"mid":"m","name":"N","file":{"media_mid":"file"},"album":{"name":"A","mid":"album"}}]}}}}"""
        )
        val legacy = JSONObject(
            """{"code":0,"data":{"song":{"list":[{"songid":97773,"songmid":"m","songname":"N","strMediaMid":"file","albummid":"album","albumname":"A"}]}}}"""
        )
        assertEquals(keys, parseQQMusicuSearchSongs(current).single().qqMusicKeys)
        assertEquals(keys, parseQQMusicLegacySearchSongs(legacy).single().qqMusicKeys)
    }

    @Test
    fun `lists without usable songs and non-integer codes are failures`() {
        listOf(
            """{"code":0,"req":{"code":0,"data":{"body":{"item_song":[{"mid":"","name":"N"}]}}}}""",
            """{"code":"denied","req":{"code":0,"data":{"body":{"item_song":[]}}}}""",
            """{"code":0,"req":{"code":0,"subcode":"denied","data":{"body":{"item_song":[]}}}}"""
        ).forEach { raw ->
            assertThrows(raw, QQMusicResponseException::class.java) { parseQQMusicuSearchSongs(JSONObject(raw)) }
        }
        listOf(
            """{"code":0,"data":{"song":{"list":[{"songmid":"","songname":"N"}]}}}""",
            """{"code":"denied","data":{"song":{"list":[]}}}""",
            """{"code":0,"subcode":"denied","data":{"song":{"list":[]}}}"""
        ).forEach { raw ->
            assertThrows(raw, QQMusicResponseException::class.java) { parseQQMusicLegacySearchSongs(JSONObject(raw)) }
        }

        // 混合列表只丢掉不完整的条目
        val mixed = parseQQMusicLegacySearchSongs(
            JSONObject(
                """{"code":0,"subcode":0,"data":{"song":{"list":[""" +
                    """{"songmid":"","songname":"N"},{"songmid":"m","songname":"Song"}]}}}"""
            )
        )
        assertEquals(listOf("m"), mixed.map { it.id })
    }

    @Test
    fun `musicu payload carries the web client identity`() {
        val payload = JSONObject(buildQQMusicuPayload("req", "module", "method", JSONObject().put("k", "v")))

        assertEquals(11, payload.getJSONObject("comm").getInt("ct"))
        assertEquals("1003006", payload.getJSONObject("comm").getString("cv"))
        assertEquals("v", payload.getJSONObject("req").getJSONObject("param").getString("k"))
    }

    @Test
    fun `duration formatting clamps negative values`() {
        assertEquals("0:00", formatQQMusicDuration(-5))
        assertEquals("61:01", formatQQMusicDuration(3661))
    }

    @Test
    fun `fallback never swallows cancellation`() {
        val cancellation = CancellationException("stop")
        var secondCalled = false

        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking {
                searchQQMusicWithFallback(listOf({ throw cancellation }, { secondCalled = true; emptyList() }))
            }
        }

        assertSame(cancellation, thrown)
        assertEquals(false, secondCalled)
    }

    @Test
    fun `fallback stops at throttling but keeps an earlier empty answer`() {
        var thirdCalled = false
        val songs = runBlocking {
            searchQQMusicWithFallback(
                listOf({ emptyList() }, { throw QQMusicHttpException(429) }, { thirdCalled = true; emptyList() })
            )
        }

        assertTrue(songs.isEmpty())
        assertEquals(false, thirdCalled)
    }

    @Test
    fun `fallback reports every failed backend`() {
        val reported = mutableListOf<Int>()
        val first = IllegalStateException("first")

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                searchQQMusicWithFallback(
                    listOf({ throw first }, { throw QQMusicHttpException(503) }),
                    onBackendFailure = { index, _ -> reported += index }
                )
            }
        }

        assertSame(first, thrown)
        assertEquals(listOf(0, 1), reported)
        assertEquals("HTTP 503", thrown.suppressed.single().message)
        assertTrue(QQMusicHttpException(503).isRetryable)
        assertTrue(!QQMusicHttpException(429).isRetryable)
        assertTrue(!QQMusicHttpException(404).isRetryable)
    }
}
