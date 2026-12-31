package moe.ouom.neriplayer.platform.netease.podcast

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.netease.crypto.CryptoMode
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock

/** 这些地址和参数是逐个对着线上接口试出来的，改动之前先确认服务端还认 */
class NeteaseClientPodcastRequestsTest {
    private val sent = ArrayList<String>()
    private val client = mock(NeteaseClient::class.java) { call ->
        when (call.method.name) {
            "request" -> {
                assertEquals(CryptoMode.API, call.getArgument(2))
                sent += "${call.getArgument<String>(0)} ${call.getArgument<Map<String, Any>>(1).toSortedMap()}"
            }
            "callWeApi", "searchSongsCancellable" -> sent += "${call.method.name} " +
                call.arguments.filterNot { it is Boolean || it is kotlin.coroutines.Continuation<*> }.joinToString(" ") {
                    if (it is Map<*, *>) it.toSortedMap(compareBy(Any?::toString)).toString() else it.toString()
                }
        }
        ""
    }
    private val requests = NeteaseClientPodcastRequests(client)

    @Test
    fun `browsing does not need an account`() {
        requests.categories()
        requests.recommended()
        requests.hot(categoryId = null, limit = 30, offset = 0)
        requests.hot(categoryId = 3L, limit = 30, offset = 60)
        requests.radio(11L)
        requests.programs(11L, limit = 100, offset = 100, oldestFirst = true)
        requests.recommendedIn(3L, limit = 30)
        requests.hostRadios(77L)
        assertEquals(
            listOf(
                "https://music.163.com/api/djradio/category/get {}",
                "https://music.163.com/api/djradio/recommend/v1 {}",
                "https://music.163.com/api/djradio/hot/v1 {limit=30, offset=0}",
                "https://music.163.com/api/djradio/hot {cateId=3, limit=30, offset=60}",
                "https://music.163.com/api/djradio/get {id=11}",
                "https://music.163.com/api/dj/program/byradio {asc=true, limit=100, offset=100, radioId=11}",
                "https://music.163.com/api/djradio/recommend {cateId=3, limit=30, offset=0}",
                "https://music.163.com/api/djradio/get/byuser {userId=77}"
            ),
            sent
        )
    }

    @Test
    fun `podcasts and episodes are searched in different places`() = runBlocking {
        requests.searchRadios("night", limit = 30)
        requests.searchPrograms("night", limit = 20, offset = 40)
        assertEquals(
            listOf(
                "searchSongsCancellable night 30 0 1009",
                "https://music.163.com/api/search/voice/get {keyword=night, limit=20, offset=40, scene=normal}"
            ),
            sent
        )
    }

    @Test
    fun `subscriptions go through the signed in session`() = runBlocking {
        requests.subscriptions(limit = 100, offset = 0)
        requests.setSubscribed(11L, subscribed = true)
        requests.setSubscribed(11L, subscribed = false)
        assertEquals(
            listOf(
                "callWeApi /djradio/get/subed {limit=100, offset=0, total=true}",
                "callWeApi /djradio/sub {id=11}",
                "callWeApi /djradio/unsub {id=11}"
            ),
            sent
        )
    }
}
