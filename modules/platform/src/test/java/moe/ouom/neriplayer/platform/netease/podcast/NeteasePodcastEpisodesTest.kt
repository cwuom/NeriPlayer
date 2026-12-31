package moe.ouom.neriplayer.platform.netease.podcast

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class NeteasePodcastEpisodesTest {
    private val calls = ArrayList<String>()
    private var answer: (String) -> String = { error("not expected: $it") }
    private val requests = mock(NeteasePodcastRequests::class.java) { call ->
        val arguments = call.arguments.filterNot { it is kotlin.coroutines.Continuation<*> }.joinToString(":")
        "${call.method.name}:$arguments".also(calls::add).let(answer)
    }
    private val episodes = NeteasePodcastEpisodes(requests)

    private fun find(songId: Long = 9001L, title: String = "The first ferry", podcast: String = "Night Harbour") =
        runBlocking { episodes.programId(songId, title, podcast) }

    private fun programs(vararg ids: Long, more: Boolean = false) =
        """{"code":200,"more":$more,"programs":[${ids.joinToString { program(it) }}]}"""

    private fun found(vararg ids: Long) =
        """{"code":200,"data":{"resources":[${ids.joinToString { """{"baseInfo":${program(it)}}""" }}]}}"""

    /** 音频编号是节目编号加 8500 */
    private fun program(id: Long) = """{"id":$id,"name":"Episode $id","mainSong":{"id":${id + 8500}}}"""

    private fun podcasts(vararg radios: Pair<Long, String>) =
        """{"code":200,"djRadios":[${radios.joinToString { (id, name) -> """{"id":$id,"name":"$name"}""" }}]}"""

    private val hosted = """{"code":200,"songs":[{"id":9001,"name":"","djId":77}]}"""

    @Test
    fun `an episode that was listed needs no request`() {
        episodes.remember(listOf(NeteasePodcastProgram(id = 501L, songId = 9001L, name = "The first ferry", radioName = "Night Harbour")))
        assertEquals(501L, find())
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `a song without a host is not an episode`() {
        answer = { """{"code":200,"songs":[{"id":9001,"djId":0}]}""" }
        assertNull(find())
        assertNull(find())
        assertEquals("asked once", listOf("songDetail:9001"), calls)
    }

    /** 说不准时不能当成普通歌曲，不然评论会发到歌曲的区里 */
    @Test
    fun `a song the server says nothing about is not taken for an ordinary one`() {
        answer = { if (it.startsWith("songDetail")) """{"code":200,"songs":[]}""" else found(501L) }
        assertEquals(501L, find())
        assertEquals(404, (runCatching { find(songId = 9100L) }.exceptionOrNull() as NeteaseApiException).code)
        assertEquals(0, calls.count { it.startsWith("hostRadios") })
    }

    @Test
    fun `the title finds it and the answer is remembered`() {
        answer = { if (it.startsWith("songDetail")) hosted else found(500L, 501L) }
        assertEquals(501L, find())
        assertEquals(listOf("songDetail:9001", "searchPrograms:The first ferry:20:0"), calls)
        assertEquals(501L, find())
        assertEquals("the other results are known as well", 500L, find(songId = 9000L))
        assertEquals(2, calls.size)
    }

    @Test
    fun `a common title is looked up in the podcast itself`() {
        answer = {
            when {
                it.startsWith("songDetail") -> hosted
                it.startsWith("searchPrograms") -> found(1L)
                it.startsWith("hostRadios") -> podcasts(10L to "Another show", 11L to "Night Harbour")
                it == "programs:11:200:0:false" -> programs(700L, more = true)
                it == "programs:11:200:200:false" -> programs(501L, more = true)
                else -> error("not expected: $it")
            }
        }
        assertEquals(501L, find())
        assertEquals("hostRadios:77", calls[2])
    }

    @Test
    fun `a renamed podcast is found among the others of the host`() {
        answer = {
            when {
                it.startsWith("songDetail") -> hosted
                it.startsWith("hostRadios") -> podcasts(10L to "Another show", 11L to "New name")
                it.startsWith("programs:10") -> programs(700L)
                it.startsWith("programs:11") -> programs(501L)
                else -> throw IOException("search is down")
            }
        }
        assertEquals("the search is not the only way", 501L, find())
        assertEquals("nothing to search for", 501L, NeteasePodcastEpisodes(requests).let { runBlocking { it.programId(9001L, " ", "") } })
        assertEquals(1, calls.count { it.startsWith("searchPrograms") })
    }

    @Test
    fun `one lookup does not use up what the server allows`() {
        answer = {
            when {
                it.startsWith("songDetail") -> hosted
                it.startsWith("searchPrograms") -> found()
                it.startsWith("hostRadios") -> podcasts(10L to "One", 11L to "Two", 12L to "Three")
                it.startsWith("programs:10") -> programs(700L)
                else -> programs(701L, more = true)
            }
        }
        val failure = runCatching { find() }.exceptionOrNull()
        assertEquals(404, (failure as NeteaseApiException).code)
        assertEquals(
            listOf("programs:10:200:0:false", "programs:11:200:0:false", "programs:11:200:200:false", "programs:11:200:400:false"),
            calls.filter { it.startsWith("programs") }
        )
    }

    /** 三千期的播客从头翻要翻很久，歌曲详情里写着大约是第几期 */
    @Test
    fun `an old episode of a long podcast is looked up around its number`() {
        fun numbered(number: Int) = """{"code":200,"songs":[{"id":9001,"djId":77,"al":{"id":0,"name":"[DJ节目]Someone的DJ节目 第${number}期"}}]}"""
        var number = 1200
        var count = 3000
        answer = {
            when {
                it.startsWith("songDetail") -> numbered(number)
                it.startsWith("searchPrograms") -> found()
                it.startsWith("hostRadios") -> """{"code":200,"djRadios":[{"id":11,"name":"Night Harbour","programCount":$count}]}"""
                it == "programs:11:200:1050:true" || it == "programs:11:200:200:false" -> programs(501L, more = true)
                else -> programs(700L, more = true)
            }
        }
        fun pages() = calls.filter { it.startsWith("programs") }.also { calls.clear() }
        assertEquals(501L, find())
        assertEquals(listOf("programs:11:200:1050:true"), pages())

        fun again() = runBlocking { NeteasePodcastEpisodes(requests).programId(9001L, "The first ferry", "Night Harbour") }
        number = 3
        assertEquals("the number was no help", 501L, again())
        assertEquals(listOf("programs:11:200:0:true", "programs:11:200:0:false", "programs:11:200:200:false"), pages())
        count = 200
        assertEquals("one page holds all of a short one", 501L, again())
        assertEquals(listOf("programs:11:200:0:false", "programs:11:200:200:false"), pages())
    }

    @Test
    fun `the next lookup goes on where the last one stopped`() {
        answer = {
            when {
                it.startsWith("songDetail") -> """{"code":200,"songs":[{"id":${it.substringAfter(":")},"djId":77}]}"""
                it.startsWith("searchPrograms") -> found()
                it.startsWith("hostRadios") -> podcasts(11L to "Night Harbour")
                it.startsWith("programs:11:200:800") -> programs(501L, more = true)
                it.startsWith("programs:11:200:1000") -> programs(502L)
                else -> programs(700L, more = true)
            }
        }
        assertEquals(404, (runCatching { find() }.exceptionOrNull() as NeteaseApiException).code)
        assertEquals(501L, find())
        assertEquals(502L, find(songId = 9002L))
        assertEquals(listOf(0, 200, 400, 600, 800, 1000), offsets())

        assertTrue(runCatching { find(songId = 9999L) }.isFailure)
        assertEquals("at the end it starts over, new episodes are at the top", listOf(0, 200, 400, 600), offsets().drop(6))
    }

    @Test
    fun `two questions at the same time are answered by one lookup`() = runBlocking {
        answer = { if (it.startsWith("songDetail")) hosted else found(501L) }
        val answers = List(2) { async(Dispatchers.Default) { episodes.programId(9001L, "The first ferry", "Night Harbour") } }.awaitAll()
        assertEquals(listOf(501L, 501L), answers)
        assertEquals(2, calls.size)
    }

    private fun offsets() = calls.filter { it.startsWith("programs") }.map { it.split(":")[3].toInt() }

    @Test
    fun `a refusal is passed on with its reason`() {
        answer = { if (it.startsWith("songDetail")) hosted else """{"code":406}""" }
        assertTrue(runCatching { find() }.exceptionOrNull() is NeteaseThrottledException)
        answer = { if (it.startsWith("songDetail")) """{"songs":[],"code":200}""" else """{"code":406}""" }
        assertTrue("only the search was left", runCatching { find() }.exceptionOrNull() is NeteaseThrottledException)
    }
}
