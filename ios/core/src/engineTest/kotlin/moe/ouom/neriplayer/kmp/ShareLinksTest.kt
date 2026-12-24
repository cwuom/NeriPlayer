package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.app.ShareLinks
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport

class ShareLinksTest {
    private val http = object : HttpTransport {
        override suspend fun execute(request: HttpRequest) =
            HttpResponse(200, emptyMap(), emptyMap(), ByteArray(0), finalUrl = "https://y.music.163.com/m/playlist?id=77&userid=1")
    }

    private suspend fun find(text: String): Triple<Platform, CollectionKind, String>? =
        ShareLinks(http).collection(text)?.let { ref: CollectionRef -> Triple(ref.platform, ref.kind, ref.id) }

    @Test
    fun linksInsideSharedTextAreRecognized() = runTest {
        assertEquals(Triple(Platform.NETEASE, CollectionKind.PLAYLIST, "24381616"), find("分享歌单: 夜里听 https://music.163.com/#/playlist?id=24381616 (来自@网易云音乐)"))
        assertEquals(Triple(Platform.NETEASE, CollectionKind.ALBUM, "18905"), find("https://music.163.com/album?id=18905"))
        assertEquals(Triple(Platform.BILIBILI, CollectionKind.VIDEO, "BV1L9Uoa9EUx"), find("【标题】https://www.bilibili.com/video/BV1L9Uoa9EUx/?share=1"))
        assertEquals(Triple(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, "1234"), find("https://space.bilibili.com/9/favlist?fid=1234&ftype=create"))
        assertEquals(Triple(Platform.BILIBILI, CollectionKind.SEASON, "3301"), find("https://space.bilibili.com/9/lists/3301?type=season"))
        assertEquals(Triple(Platform.NETEASE, CollectionKind.PLAYLIST, "77"), find("https://163cn.tv/AbCdE"), "短链要跟着跳转")
        assertNull(find("https://example.com/playlist?id=1"))
        assertNull(find("没有链接"))
    }
}
