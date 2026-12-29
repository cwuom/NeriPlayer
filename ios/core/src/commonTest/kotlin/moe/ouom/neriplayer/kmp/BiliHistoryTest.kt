package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport

class BiliHistoryTest {
    private val asked = mutableListOf<String>()
    private var duringSwitch: suspend () -> Unit = {}
    private val api: BiliApi = BiliApi(object : HttpTransport {
        override suspend fun execute(request: HttpRequest): HttpResponse {
            asked += request.url.substringAfterLast('/')
            if ("history/shadow" in request.url) duringSwitch()
            return HttpResponse(200, emptyMap(), emptyMap(), """{"code":0,"data":false}""".encodeToByteArray())
        }
    })

    private suspend fun signIn(user: String) = api.setCookies(mapOf("SESSDATA" to user, "bili_jct" to "token-$user"))

    /** 先问账号有没有暂停历史记录，等回答的工夫换了账号，就不能把上一个人听的记到新账号里 */
    @Test
    fun progressIsNotWrittenIntoAnotherAccount() = runTest {
        signIn("a")
        api.reportProgress("BV1", 1, 30)
        assertEquals(listOf("shadow", "heartbeat"), asked)
        duringSwitch = { signIn("b") }
        api.reportProgress("BV1", 1, 45)
        assertEquals(listOf("shadow", "heartbeat", "shadow"), asked)
    }
}
