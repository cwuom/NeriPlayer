package moe.ouom.neriplayer.platform.playlistimport.source

import moe.ouom.neriplayer.platform.bilibili.api.client.BiliTestReply
import moe.ouom.neriplayer.platform.bilibili.api.client.biliClientTest
import org.junit.Assert.assertEquals
import org.junit.Test

class BiliImportSourceTest {
    @Test
    fun `videos that could not be read are counted even without the folder info`() = biliClientTest(
        route = { request ->
            when (request.url.encodedPath) {
                "/x/v3/fav/folder/info" -> BiliTestReply("""{"code":-500}""", code = 500)
                "/x/v3/fav/resource/list" -> when (request.url.queryParameter("pn")) {
                    "1" -> page(1L, 2L)
                    "3" -> page(3L)
                    else -> BiliTestReply("""{"code":-500}""", code = 500)
                }
                else -> null
            }
        }
    ) { _, client ->
        val playlist = checkNotNull(BiliImportSource(client).favorite(1001L))

        assertEquals(listOf("video 1", "video 2", "video 3"), playlist.entries.map { it.title })
        assertEquals(42, playlist.missingCount)
    }

    private fun page(vararg ids: Long): BiliTestReply {
        val videos = ids.joinToString(",") { """{"type":2,"id":$it,"bvid":"BV$it","title":"video $it","duration":200}""" }
        return BiliTestReply("""{"code":0,"data":{"info":{"id":1001,"media_count":45},"medias":[$videos],"has_more":true}}""")
    }
}
