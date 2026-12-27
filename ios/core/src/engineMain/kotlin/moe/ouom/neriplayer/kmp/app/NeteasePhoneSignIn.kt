package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.engine.account.NeteasePhoneForm
import moe.ouom.neriplayer.kmp.crypto.Md5
import moe.ouom.neriplayer.kmp.crypto.secureRandomHex
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.cookieHeader
import moe.ouom.neriplayer.kmp.net.encodeQuery
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.requireSuccess
import moe.ouom.neriplayer.kmp.netease.NeteaseCipher
import moe.ouom.neriplayer.platform.netease.api.auth.NeteasePhoneLoginResult

enum class PhoneSignInStep {
    CODE_SENT,
    DONE,
    BAD_NUMBER,
    /** 网易云拦下了现在的网络，换个网络或者改用扫码 */
    NETWORK_BLOCKED,
    /** 账号要做安全验证，这里做不了，改用扫码 */
    NEEDS_VERIFICATION,
    /** 验证码或密码不对、发得太频繁，[PhoneSignInAnswer.message] 是网易云的原话 */
    REJECTED
}

data class PhoneSignInAnswer(val step: PhoneSignInStep, val message: String? = null, val account: AccountInfo? = null)

/** 用手机号登录网易云：短信验证码或密码。密码只以摘要发出去，这里不保存 */
class NeteasePhoneSignIn internal constructor(
    private val http: HttpTransport,
    /** 每次登录一开始就要一个，拿到凭据再交给它。中途取消了的不会再登录进去 */
    private val begin: () -> suspend (Map<String, String>) -> AccountInfo
) {
    private val lock = Mutex()

    @Throws(NeriException::class, CancellationException::class)
    suspend fun sendCode(countryCode: String, number: String): PhoneSignInAnswer = guarded {
        val form = NeteasePhoneForm.of(countryCode, number) ?: return@guarded PhoneSignInAnswer(PhoneSignInStep.BAD_NUMBER)
        lock.withLock { post(form.sendCode, LinkedHashMap()) { PhoneSignInAnswer(PhoneSignInStep.CODE_SENT) } }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun signInWithCode(countryCode: String, number: String, code: String): PhoneSignInAnswer =
        login(countryCode, number) { it.withCode(code, secureRandomHex(16)) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun signInWithPassword(countryCode: String, number: String, password: String): PhoneSignInAnswer =
        login(countryCode, number) { it.withPassword(Md5.hex(password), secureRandomHex(16)) }

    /** 每次都从空的 Cookie 开始：上一次没成功的登录可能已经下发过账号凭据，不能带进这一次 */
    private suspend fun login(countryCode: String, number: String, request: (NeteasePhoneForm) -> Pair<String, String>): PhoneSignInAnswer = guarded {
        val form = NeteasePhoneForm.of(countryCode, number) ?: return@guarded PhoneSignInAnswer(PhoneSignInStep.BAD_NUMBER)
        val cookies = LinkedHashMap<String, String>()
        val signIn = begin()
        lock.withLock {
            post(request(form), cookies) { response ->
                // 有时凭据只写在响应头里
                if (cookies[CREDENTIAL] == null) response.headers["x-refresh-token"]?.takeIf { it.isNotBlank() }?.let { cookies[CREDENTIAL] = it }
                if (cookies[CREDENTIAL] == null) throw NeriException(ErrorKind.BAD_RESPONSE, "netease phone login gave no credential")
                PhoneSignInAnswer(PhoneSignInStep.DONE, account = signIn(cookies))
            }
        }
    }

    private suspend fun post(
        request: Pair<String, String>,
        cookies: MutableMap<String, String>,
        onSuccess: suspend (HttpResponse) -> PhoneSignInAnswer
    ): PhoneSignInAnswer {
        val (path, body) = request
        val response = http.execute(
            HttpRequest(
                url = "https://music.163.com$path", method = "POST",
                headers = buildMap {
                    put("Accept", "*/*")
                    put("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                    put("Referer", "https://music.163.com/")
                    put("Origin", "https://music.163.com")
                    put("User-Agent", USER_AGENT)
                    put("x-os", "web")
                    put("Content-Type", "application/x-www-form-urlencoded")
                    cookieHeader(cookies)?.let { put("Cookie", it) }
                },
                body = encodeQuery(NeteaseCipher.weapi(body)).encodeToByteArray()
            )
        ).requireSuccess("netease phone login")
        cookies += response.cookies
        // 回复里有手机号和昵称，出错时也不能把原文带出去
        val text = response.text()
        val code = parseJsonObject(text).int("code")
        if (code == 200) return onSuccess(response)
        return when (val failure = NeteasePhoneForm.failure(text)) {
            is NeteasePhoneLoginResult.RiskControlled -> PhoneSignInAnswer(PhoneSignInStep.NETWORK_BLOCKED)
            is NeteasePhoneLoginResult.VerificationRequired -> PhoneSignInAnswer(PhoneSignInStep.NEEDS_VERIFICATION, failure.message)
            is NeteasePhoneLoginResult.Rejected -> PhoneSignInAnswer(PhoneSignInStep.REJECTED, failure.message)
            else -> throw NeriException(ErrorKind.BAD_RESPONSE, "netease phone login: code=$code")
        }
    }

    private companion object {
        const val CREDENTIAL = "MUSIC_U"
        const val USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36 Edg/149.0.0.0"
    }
}
