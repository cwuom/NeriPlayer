package moe.ouom.neriplayer.platform.bilibili.api.client

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** 只有 Android 自带的 JSON 会把显式的 null 读成 "null" 这个词，普通单元测试里的实现读不出这个问题 */
@RunWith(AndroidJUnit4::class)
class BiliClientExplicitNullTest {
    @Test
    fun `a video without title or number is not listed as a song called null`() = biliClientTest(
        route = { request ->
            json(
                if ("fav/resource/list" in request.url.encodedPath) {
                    """{"code":0,"data":{"info":{"id":1001,"title":null,"media_count":1},"has_more":false,"medias":[
                      {"type":2,"id":11,"bvid":null,"bv_id":null,"title":null,"cover":null,"upper":{"mid":5,"name":null}}
                    ]}}"""
                } else if ("seasons_archives_list" in request.url.encodedPath) {
                    """{"code":0,"data":{"meta":{"total":1},"archives":[{"aid":11,"bvid":null,"title":null,"pic":null}]}}"""
                } else {
                    wbiNavResponse()
                }
            )
        }
    ) { _, client ->
        val page = client.getFavFolderContents(1001L)
        val video = page.items.single()
        assertEquals(listOf("", "", "", ""), listOf(page.info.title, video.title, video.coverUrl, video.upperName))
        assertNull(video.bvid)

        val archive = client.getCollectionArchives(mid = 42L, seasonId = 3001L).items.single()
        assertEquals(listOf("", "", ""), listOf(archive.title, archive.bvid, archive.coverUrl))
    }
}
