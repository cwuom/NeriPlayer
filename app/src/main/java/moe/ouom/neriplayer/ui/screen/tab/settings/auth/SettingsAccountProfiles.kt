package moe.ouom.neriplayer.ui.screen.tab.settings.auth

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.bilibili.auth.BiliAuthBundle
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAuthBundle
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.youtube.api.auth.normalized
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeAccountProfileClient
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeAccountProfileResult
import moe.ouom.neriplayer.platform.youtube.api.transport.accountSessionIdentity
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject

private const val TAG = "SettingsAccountProfiles"

internal data class SettingsAccountProfile(
    val nickname: String,
    val avatarUrl: String?
)

/** 资料读取结果; 只有平台明确判定登录失效时才是 [SignedOut], 网络失败不算 */
internal sealed interface SettingsAccountProfileLoad {
    data class Loaded(val profile: SettingsAccountProfile) : SettingsAccountProfileLoad
    data object SignedOut : SettingsAccountProfileLoad
    data object Unavailable : SettingsAccountProfileLoad
}

internal fun SettingsAccountProfile?.asProfileLoad(): SettingsAccountProfileLoad =
    this?.let(SettingsAccountProfileLoad::Loaded) ?: SettingsAccountProfileLoad.Unavailable

internal fun SettingsAccountProfileLoad.profileOrNull(): SettingsAccountProfile? =
    (this as? SettingsAccountProfileLoad.Loaded)?.profile

internal data class SettingsAccountProfileRequest(
    val hasSavedAuthorization: Boolean,
    val savedAt: Long,
    val authorizationIdentity: String? = null
)

internal class SettingsAccountAuthorizationSnapshot(cookies: Map<String, String>) {
    private val values = cookies.toMap()
    val identity: String = authorizationIdentity(values)
    val neteaseSignedIn: Boolean = NeteaseAuthBundle(values).hasLoginCookies()
    val biliSignedIn: Boolean = BiliAuthBundle(values).hasLoginCookies()
    val biliUserId: Long? = values["DedeUserID"]?.trim()?.toLongOrNull()?.takeIf { it > 0L }

    fun matches(cookies: Map<String, String>): Boolean = identity == authorizationIdentity(cookies)

    fun newNeteaseProfileClient(): NeteaseClient = NeteaseClient { "" }.also {
        it.setPersistedCookies(values)
    }

    override fun equals(other: Any?): Boolean =
        other is SettingsAccountAuthorizationSnapshot && identity == other.identity

    override fun hashCode(): Int = identity.hashCode()

    override fun toString(): String = "SettingsAccountAuthorizationSnapshot"
}

private fun authorizationIdentity(cookies: Map<String, String>): String =
    cookies.entries.sortedBy { it.key }.joinToString(separator = "") { (key, value) ->
        "${key.length}:$key${value.length}:$value"
    }.encodeUtf8().sha256().hex()

internal class SettingsYouTubeAccountAuthorizationSnapshot(auth: YouTubeAuthBundle) {
    // 续期每十分钟换一次 *PSIDTS/*SIDCC, 身份只认账号会话, 否则每次续期都会作废资料重读
    val identity: String = youtubeAccountIdentity(auth)

    fun matches(auth: YouTubeAuthBundle): Boolean = identity == youtubeAccountIdentity(auth)

    override fun equals(other: Any?): Boolean =
        other is SettingsYouTubeAccountAuthorizationSnapshot && identity == other.identity

    override fun hashCode(): Int = identity.hashCode()

    override fun toString(): String = "SettingsYouTubeAccountAuthorizationSnapshot"
}

private fun youtubeAccountIdentity(auth: YouTubeAuthBundle): String =
    auth.normalized().accountSessionIdentity().encodeUtf8().sha256().hex()

internal data class SettingsAccountProfileState(
    val profile: SettingsAccountProfile? = null,
    val loading: Boolean = false,
    val signedOut: Boolean = false
)

@Composable
internal fun rememberSettingsAccountProfile(
    request: SettingsAccountProfileRequest,
    isActive: Boolean,
    loadProfile: suspend () -> SettingsAccountProfile?
): SettingsAccountProfileState = rememberSettingsAccountProfileLoad(request, isActive) {
    loadSettingsAccountProfileSafely(loadProfile).asProfileLoad()
}

@Composable
internal fun rememberSettingsAccountProfileLoad(
    request: SettingsAccountProfileRequest,
    isActive: Boolean,
    loadProfile: suspend () -> SettingsAccountProfileLoad
): SettingsAccountProfileState {
    var state by remember(request) { mutableStateOf(SettingsAccountProfileState()) }
    var loaded by remember(request) { mutableStateOf(false) }
    var activeLoad by remember(request) { mutableStateOf<Any?>(null) }
    val currentLoader by rememberUpdatedState(loadProfile)

    LaunchedEffect(request, isActive) {
        if (!isActive || !request.hasSavedAuthorization) {
            activeLoad = null
            state = state.copy(loading = false)
            return@LaunchedEffect
        }
        if (loaded) return@LaunchedEffect
        val loadToken = Any()
        activeLoad = loadToken
        state = state.copy(loading = true)
        try {
            val result = currentLoader()
            currentCoroutineContext().ensureActive()
            state = SettingsAccountProfileState(
                profile = result.profileOrNull(),
                signedOut = result == SettingsAccountProfileLoad.SignedOut
            )
            loaded = result !is SettingsAccountProfileLoad.Unavailable
        } finally {
            if (activeLoad === loadToken) {
                activeLoad = null
                state = state.copy(loading = false)
            }
        }
    }
    return state
}

internal suspend fun loadSettingsAccountProfileSafely(
    loadProfile: suspend () -> SettingsAccountProfile?
): SettingsAccountProfile? = try {
    loadProfile()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    NPLogger.fallback(TAG, "Account profile load failed, keeping saved session", error)
    // 资料读取失败不代表本地授权已被清除
    null
}

internal suspend fun loadBiliAccountProfile(
    authorization: SettingsAccountAuthorizationSnapshot
): SettingsAccountProfile? {
    val userId = authorization.biliUserId ?: return null
    if (!authorization.matches(AppContainer.biliCookieRepo.getCookiesOnce())) return null
    val profile = AppContainer.biliClient.getUploaderProfile(userId)
    if (profile.mid != userId || !authorization.matches(AppContainer.biliCookieRepo.getCookiesOnce())) return null
    return settingsAccountProfile(profile.name, profile.faceUrl)
}

internal suspend fun loadNeteaseAccountProfile(
    authorization: SettingsAccountAuthorizationSnapshot
): SettingsAccountProfile? =
    withContext(Dispatchers.IO) {
        if (!authorization.matches(AppContainer.neteaseCookieRepo.getCookiesOnce())) return@withContext null
        // 独立只读会话避免共享客户端尚未切换授权时读到旧账号
        val client = authorization.newNeteaseProfileClient()
        try {
            val profile = parseNeteaseAccountProfile(client.getCurrentUserAccount())
            currentCoroutineContext().ensureActive()
            profile.takeIf { authorization.matches(AppContainer.neteaseCookieRepo.getCookiesOnce()) }
        } finally {
            client.evictConnections()
        }
    }

internal suspend fun loadYouTubeAccountProfile(
    authorization: SettingsYouTubeAccountAuthorizationSnapshot
): SettingsAccountProfileLoad = loadYouTubeAccountProfileIfCurrent(
    authorization = authorization,
    readCurrentAuth = AppContainer.youtubeAuthRepo::getAuthOnce,
    isEnabled = YouTubeFeatureGate::isEnabled
) { currentAuth -> AppContainer.youtubeAccountProfileClient.getAccountProfile(currentAuth) }

/** 失败后的重读间隔; 代理或网络抖一下不该让资料一直显示不可用 */
internal val YOUTUBE_ACCOUNT_PROFILE_RETRY_DELAYS_MS = listOf(2_000L, 5_000L)

/** 同一账号最近一次读到的资料, 只在网络失败时顶上, 平台判定登录失效时立即作废 */
private object YouTubeAccountProfileMemory {
    @Volatile
    private var last: Pair<String, SettingsAccountProfile>? = null

    fun remember(identity: String, profile: SettingsAccountProfile) {
        last = identity to profile
    }

    fun recall(identity: String): SettingsAccountProfile? = last?.takeIf { it.first == identity }?.second

    fun forget() {
        last = null
    }
}

@VisibleForTesting
internal fun clearYouTubeAccountProfileMemoryForTest() = YouTubeAccountProfileMemory.forget()

internal suspend fun loadYouTubeAccountProfileIfCurrent(
    authorization: SettingsYouTubeAccountAuthorizationSnapshot,
    readCurrentAuth: () -> YouTubeAuthBundle,
    isEnabled: () -> Boolean,
    retryDelaysMs: List<Long> = YOUTUBE_ACCOUNT_PROFILE_RETRY_DELAYS_MS,
    loadProfile: suspend (YouTubeAuthBundle) -> YouTubeAccountProfileResult
): SettingsAccountProfileLoad {
    val attempts = retryDelaysMs.size + 1
    var consecutiveGuestPages = 0
    for (attempt in 0 until attempts) {
        if (attempt > 0) delay(retryDelaysMs[attempt - 1])
        // 用读取时的最新存档发请求, 快照里的 *PSIDTS 可能已经续期作废
        val current = readCurrentAuth()
        if (!isEnabled() || !authorization.matches(current)) return SettingsAccountProfileLoad.Unavailable
        val result = try {
            loadProfile(current)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.fallback(TAG, "YouTube account profile attempt ${attempt + 1}/$attempts failed", error)
            null
        }
        currentCoroutineContext().ensureActive()
        if (!isEnabled() || !authorization.matches(readCurrentAuth())) return SettingsAccountProfileLoad.Unavailable
        when (result) {
            is YouTubeAccountProfileResult.Loaded -> {
                val profile = settingsAccountProfile(result.profile.nickname, result.profile.avatarUrl.orEmpty())
                    ?: return SettingsAccountProfileLoad.Unavailable
                YouTubeAccountProfileMemory.remember(authorization.identity, profile)
                return SettingsAccountProfileLoad.Loaded(profile)
            }
            YouTubeAccountProfileResult.SignedOut -> {
                // 单次游客页可能撞上续期或风控抖动, 必须紧挨着读到两次才算登录失效;
                // 重试用完时只有一次也不算, 按读取失败处理
                consecutiveGuestPages++
                if (consecutiveGuestPages >= 2) {
                    NPLogger.w(TAG, "YouTube returned a guest page twice, treating the saved login as expired")
                    YouTubeAccountProfileMemory.forget()
                    return SettingsAccountProfileLoad.SignedOut
                }
            }
            YouTubeAccountProfileResult.Unavailable -> return SettingsAccountProfileLoad.Unavailable
            null -> consecutiveGuestPages = 0
        }
    }
    return YouTubeAccountProfileMemory.recall(authorization.identity)
        ?.let(SettingsAccountProfileLoad::Loaded)
        ?: SettingsAccountProfileLoad.Unavailable
}

internal fun parseNeteaseAccountProfile(raw: String): SettingsAccountProfile? {
    val root = JSONObject(raw)
    if (root.optInt("code", -1) != 200) return null
    val profile = root.optJSONObject("profile") ?: return null
    if (profile.optLong("userId", 0L) <= 0L) return null
    return settingsAccountProfile(
        nickname = profile.optString("nickname"),
        avatarUrl = profile.optString("avatarUrl")
    )
}

internal fun settingsAccountProfile(nickname: String, avatarUrl: String): SettingsAccountProfile? {
    val name = nickname.trim().takeUnless { it.isEmpty() || it == "null" } ?: return null
    val avatar = avatarUrl.trim().let { url ->
        when {
            url.startsWith("//") -> "https:$url"
            url.startsWith("http://") -> "https://${url.removePrefix("http://")}"
            url.startsWith("https://") -> url
            else -> null
        }
    }
    return SettingsAccountProfile(nickname = name, avatarUrl = avatar)
}
