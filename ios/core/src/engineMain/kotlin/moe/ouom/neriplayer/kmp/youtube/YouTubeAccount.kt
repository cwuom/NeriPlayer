package moe.ouom.neriplayer.kmp.youtube

import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.engine.youtube.YouTubeLogin
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.requireSuccess

/**
 * YouTube 的登录态。
 *
 * 会话里有两项大约十分钟一换，过期后所有请求都会被当成游客，所以带登录的请求发出前先看要不要续期。
 * [save] 收到 null 表示已退出
 */
internal class YouTubeAccount(
    private val http: HttpTransport,
    private val api: YouTubeApi,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val save: (String?) -> Unit
) : YouTubeSession {
    private val lock = Mutex()
    private var login: YouTubeLogin? = null
    private var account = 0

    /** 现在登录的是哪一次，没登录时是 null */
    @Volatile
    var identity: String? = null
        private set
    private var renewedAt = 0L
    private var renewAt = 0L
    private var failures = 0

    /** 换成 [read] 给出的那份。它在轮到的时候才读，续期不会夹在中间 */
    suspend fun restore(read: suspend () -> String?) = lock.withLock { adopt(read()?.let(YouTubeLogin::read)) }

    /** 向平台确认有效并取回昵称和头像，之后才换成这一份 */
    suspend fun signIn(candidate: YouTubeLogin, confirm: () -> Unit = {}): Pair<String, String?> {
        if (!candidate.hasAccount) throw NeriException(ErrorKind.BAD_CREDENTIALS, "no youtube login cookie")
        val confirmed = confirm(candidate) ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "youtube did not accept the login")
        // 昵称拿不到不影响使用，登录本身已经确认过了
        val profile = try {
            YouTubeLogin.profile(api.music("account/account_menu", confirmed.pass(account = -1)) {}.requireSuccess("youtube").text())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            null
        }
        lock.withLock {
            confirm()
            adopt(confirmed)
            save(confirmed.save())
        }
        return profile ?: ("YouTube" to null)
    }

    /** 问一次平台现在的昵称和头像；登录已经失效时抛出 [ErrorKind.LOGIN_REQUIRED] */
    suspend fun profile(): Pair<String, String?>? = YouTubeLogin.profile(api.music("account/account_menu", personal = true) {})

    suspend fun signOut() = lock.withLock {
        adopt(null)
        save(null)
    }

    override suspend fun pass(renew: Boolean): YouTubePass? = lock.withLock {
        if (login != null && (renew || nowMs() >= renewAt)) renew(renew)
        login?.pass(account)
    }

    override suspend fun received(pass: YouTubePass, cookies: Map<String, String>) = lock.withLock { if (pass.account == account) keep(cookies) }

    private fun adopt(next: YouTubeLogin?) {
        login = next
        identity = next?.identity
        account += 1
        renewedAt = 0
        renewAt = 0
        failures = 0
    }

    private fun keep(cookies: Map<String, String>) {
        val current = login ?: return
        val next = current.updated(cookies, nowMs())
        if (next === current) return
        login = next
        save(next.save())
    }

    /** 音乐页有时会来回跳转，再问一次主站。两边都没给出完整页面时把原因抛出去，不能当成登录失效 */
    private suspend fun confirm(candidate: YouTubeLogin): YouTubeLogin? {
        var failure: Exception? = null
        for (url in YouTubeLogin.pages) {
            try {
                val html = http.execute(HttpRequest(url, headers = candidate.pageHeaders(), timeoutSeconds = 30)).requireSuccess("youtube page").text()
                return candidate.confirmed(html)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = failure ?: error
            }
        }
        throw failure as? NeriException ?: NeriException(ErrorKind.BAD_RESPONSE, "youtube page: ${failure?.message}")
    }

    private suspend fun renew(isForced: Boolean) {
        val now = nowMs()
        // 平台一直拒绝时越等越久，免得每个请求都先去碰一次壁
        if (isForced && failures >= FAILURES_BEFORE_WAITING && now < renewAt) return
        if (isForced && now - renewedAt < MIN_FORCED_MS) return
        renewedAt = now
        val headers = login?.renewalHeaders() ?: return
        val response = try {
            http.execute(HttpRequest(YouTubeLogin.RENEWAL_URL, "POST", headers, YouTubeLogin.RENEWAL_BODY.encodeToByteArray(), timeoutSeconds = 10))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: NeriException) {
            null
        }
        if (response?.status == 200) {
            failures = 0
            renewAt = now + (YouTubeLogin.renewalSeconds(response.text()) ?: DEFAULT_INTERVAL_SECONDS) * 1000
            keep(response.cookies)
        } else {
            failures += 1
            val doubled = MIN_WAIT_MS shl (failures - FAILURES_BEFORE_WAITING + 1).coerceIn(0, 9)
            renewAt = now + doubled.coerceAtMost(MAX_WAIT_MS)
        }
    }

    private fun YouTubeLogin.pass(account: Int) = YouTubePass(musicHeaders(), visitorData, account, identity)

    private companion object {
        const val DEFAULT_INTERVAL_SECONDS = 600L
        const val FAILURES_BEFORE_WAITING = 3
        const val MIN_FORCED_MS = 10_000L
        const val MIN_WAIT_MS = 60_000L
        const val MAX_WAIT_MS = 6 * 60 * 60_000L
    }
}
