package moe.ouom.neriplayer.kmp.app

import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.engine.account.NeteaseQrDevice
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.appendQuery
import moe.ouom.neriplayer.kmp.net.cookieHeader
import moe.ouom.neriplayer.kmp.net.encodeQuery
import moe.ouom.neriplayer.kmp.net.get
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.requireSuccess
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.kmp.netease.NeteaseCipher
import moe.ouom.neriplayer.kmp.playback.Subscription

enum class QrStep {
    LOADING,
    /** 等人扫码 */
    WAITING,
    /** 扫过了，等手机上点确认 */
    SCANNED,
    SIGNING_IN,
    DONE,
    /** 自动换过几张还是没人扫，等用户自己刷新 */
    EXPIRED,
    /** 平台不让用扫码登录，重试没有用 */
    REJECTED,
    FAILED
}

data class QrState(
    val step: QrStep,
    /** 画成二维码的内容 */
    val content: String? = null,
    /** 上一张过期了，这张是自动换的 */
    val isReplacement: Boolean = false,
    /** 网络不稳，还在用同一张码重试 */
    val isRetrying: Boolean = false,
    val failure: ErrorKind? = null,
    val account: AccountInfo? = null
)

/** 扫码登录：取码、等扫码和确认，成功后直接登录好 */
class QrSignIn internal constructor(
    private val scope: CoroutineScope,
    private val source: QrSource,
    private val signIn: suspend (Map<String, String>) -> AccountInfo
) {
    private val state = MutableStateFlow(QrState(QrStep.LOADING))
    private var job: Job? = null

    /** 手机上已经确认过、只差保存的登录；断网重试时不用再扫一次 */
    private var confirmed: Map<String, String>? = null

    fun observe(onChange: (QrState) -> Unit): Subscription = Subscription(scope.launch { state.collect { onChange(it) } })

    /** 开始，或者换一张新码 */
    fun start() {
        job?.cancel()
        job = scope.launch {
            try {
                confirmed?.let { finish(it) } ?: run()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: NeriException) {
                if (error.kind == ErrorKind.LOGIN_REQUIRED) confirmed = null
                state.value = QrState(QrStep.FAILED, failure = error.kind)
            }
        }
    }

    fun close() {
        job?.cancel()
    }

    private suspend fun run() {
        for (round in 0..MAX_REPLACEMENTS) {
            state.value = QrState(QrStep.LOADING, isReplacement = round > 0)
            val code = source.create()
            state.value = QrState(QrStep.WAITING, code.content, isReplacement = round > 0)
            when (val answer = follow(code)) {
                is QrAnswer.Confirmed -> return finish(answer.cookies)
                QrAnswer.Rejected -> return state.update { QrState(QrStep.REJECTED) }
                else -> Unit
            }
        }
        state.value = QrState(QrStep.EXPIRED)
    }

    /** 扫码和确认都发生在另一台设备上，偶尔一次请求失败不能让这张码作废 */
    private suspend fun follow(code: QrCode): QrAnswer {
        var glitches = 0
        while (true) {
            delay(if (glitches == 0) POLL_MS else (glitches * RETRY_STEP_MS).coerceAtMost(RETRY_MAX_MS))
            val answer = try {
                source.check(code)
            } catch (error: NeriException) {
                if (++glitches > MAX_GLITCHES) throw error
                state.update { it.copy(isRetrying = true) }
                continue
            }
            glitches = 0
            when (answer) {
                QrAnswer.Waiting -> state.update { it.copy(step = QrStep.WAITING, isRetrying = false) }
                QrAnswer.Scanned -> state.update { it.copy(step = QrStep.SCANNED, isRetrying = false) }
                else -> return answer
            }
        }
    }

    private suspend fun finish(cookies: Map<String, String>) {
        confirmed = cookies
        state.value = QrState(QrStep.SIGNING_IN)
        val account = signIn(cookies)
        confirmed = null
        state.value = QrState(QrStep.DONE, account = account)
    }

    private inline fun MutableStateFlow<QrState>.update(change: (QrState) -> QrState) {
        value = change(value)
    }

    private companion object {
        const val POLL_MS = 1_500L
        const val RETRY_STEP_MS = 1_000L
        const val RETRY_MAX_MS = 5_000L
        const val MAX_GLITCHES = 8
        const val MAX_REPLACEMENTS = 3
    }
}

internal sealed interface QrAnswer {
    data object Waiting : QrAnswer
    data object Scanned : QrAnswer
    data object Expired : QrAnswer
    data object Rejected : QrAnswer
    class Confirmed(val cookies: Map<String, String>) : QrAnswer
}

/** 一张码和它自己的 Cookie，换码之后互不影响 */
internal abstract class QrCode(val key: String, val content: String, val cookies: MutableMap<String, String>)

internal interface QrSource {
    suspend fun create(): QrCode
    suspend fun check(code: QrCode): QrAnswer
}

internal class NeteaseQrSource(private val http: HttpTransport) : QrSource {
    private class Code(key: String, cookies: MutableMap<String, String>, val device: NeteaseQrDevice) : QrCode(key, NeteaseQrDevice.content(key), cookies)

    override suspend fun create(): QrCode {
        val device = NeteaseQrDevice()
        val cookies = LinkedHashMap(device.cookies)
        val (answer, _) = post(NeteaseQrDevice.CREATE_PATH, device.createBody(now()), cookies)
        val key = answer.string("unikey")
        if (answer.int("code") != 200 || key == null) throw NeriException(ErrorKind.BAD_RESPONSE, "netease qr: code=${answer.int("code")}")
        return Code(key, cookies, device)
    }

    override suspend fun check(code: QrCode): QrAnswer {
        code as Code
        val (answer, response) = post(NeteaseQrDevice.CHECK_PATH, code.device.checkBody(code.key, now()), code.cookies)
        return when (val status = answer.int("code")) {
            801 -> QrAnswer.Waiting
            802 -> QrAnswer.Scanned
            800 -> QrAnswer.Expired
            803 -> {
                val cookies = code.device.accountCookies(code.cookies).toMutableMap()
                // 有时凭据只写在响应头里
                if (cookies[CREDENTIAL] == null) response.headers["x-refresh-token"]?.takeIf { it.isNotBlank() }?.let { cookies[CREDENTIAL] = it }
                if (cookies[CREDENTIAL] == null) throw NeriException(ErrorKind.BAD_RESPONSE, "netease qr confirmed without a credential")
                QrAnswer.Confirmed(cookies)
            }
            in REFUSALS -> QrAnswer.Rejected
            else -> throw NeriException(ErrorKind.BAD_RESPONSE, "netease qr: code=$status")
        }
    }

    private suspend fun post(path: String, body: String, cookies: MutableMap<String, String>): Pair<JsonObject, HttpResponse> {
        val response = http.execute(
            HttpRequest(
                url = "https://interface.music.163.com$path", method = "POST",
                headers = buildMap {
                    put("Accept", "*/*")
                    put("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                    put("Referer", "https://music.163.com/")
                    put("User-Agent", NeteaseQrDevice.USER_AGENT)
                    put("Content-Type", "application/x-www-form-urlencoded")
                    cookieHeader(cookies)?.let { put("Cookie", it) }
                },
                body = encodeQuery(NeteaseCipher.eapi(path, body)).encodeToByteArray()
            )
        ).requireSuccess("netease qr")
        cookies += response.cookies
        return parseJsonObject(response.text()) to response
    }

    private fun now() = Clock.System.now().toEpochMilliseconds()

    private companion object {
        const val CREDENTIAL = "MUSIC_U"

        /** 要求做验证或换登录方式，同一张码再试没有用 */
        val REFUSALS = setOf(-462, -460, 8810, 8821)
    }
}

internal class BiliQrSource(private val http: HttpTransport) : QrSource {
    private class Code(key: String, content: String) : QrCode(key, content, LinkedHashMap())

    override suspend fun create(): QrCode {
        val data = get("generate", emptyMap(), LinkedHashMap())["data"]
        return Code(
            data.string("qrcode_key") ?: throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili gave no qr key"),
            data.string("url") ?: throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili gave no qr content")
        )
    }

    override suspend fun check(code: QrCode): QrAnswer =
        when (val status = get("poll", mapOf("qrcode_key" to code.key), code.cookies)["data"].int("code")) {
            86101 -> QrAnswer.Waiting
            86090 -> QrAnswer.Scanned
            86038 -> QrAnswer.Expired
            0 -> if (code.cookies["SESSDATA"] != null) QrAnswer.Confirmed(code.cookies) else throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili qr confirmed without a session")
            else -> throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili qr: code=$status")
        }

    private suspend fun get(path: String, params: Map<String, String>, cookies: MutableMap<String, String>): JsonObject {
        val response = http.execute(
            HttpRequest(
                url = appendQuery("https://passport.bilibili.com/x/passport-login/web/qrcode/$path", params),
                headers = buildMap {
                    put("Accept", "application/json, text/plain, */*")
                    put("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                    put("Referer", "https://passport.bilibili.com/login")
                    put("User-Agent", USER_AGENT)
                    cookieHeader(cookies)?.let { put("Cookie", it) }
                }
            )
        ).requireSuccess("bilibili qr")
        cookies += response.cookies
        val root = parseJsonObject(response.text())
        if (root.int("code") != 0) throw NeriException(ErrorKind.BAD_RESPONSE, "bilibili qr: code=${root.int("code")}")
        return root
    }

    private companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}
