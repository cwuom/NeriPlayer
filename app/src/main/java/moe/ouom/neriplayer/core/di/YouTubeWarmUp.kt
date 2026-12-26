package moe.ouom.neriplayer.core.di

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.platform.youtube.api.auth.hasEffectiveAuth
import moe.ouom.neriplayer.platform.youtube.api.auth.normalized

/** 打开应用后先让首页和封面加载完 */
private const val WARM_UP_AFTER_OPENING_MS = 5_000L

/**
 * 什么时候预热 YouTube 播放
 *
 * 预热会连 YouTube，还要在主线程打开一个后台网页，启动时做会拖慢首页，进程只在后台时也用不上。
 * 常听 YouTube 的人在应用打开一会儿后预热；其他人等第一次在 YouTube 里搜索再说
 */
internal class YouTubeWarmUp {
    private val searched = MutableStateFlow(false)

    fun onSearch() {
        searched.value = true
    }

    /** 同意隐私说明、走完引导之前不能联网 */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun awaitNeeded(
        disclaimerAccepted: Flow<Boolean?>,
        onboardingCompleted: Flow<Boolean?>,
        appVisible: Flow<Boolean>,
        listensToYouTube: Flow<Boolean>
    ) {
        awaitStartupSetup(disclaimerAccepted, onboardingCompleted)
        val opened = combine(appVisible, listensToYouTube) { visible, listens -> visible && listens }
            .distinctUntilChanged()
            // 还没等够就退到后台时重新计，不在后台联网
            .transformLatest { ready ->
                if (!ready) return@transformLatest
                delay(WARM_UP_AFTER_OPENING_MS)
                emit(true)
            }
        merge(opened, searched.filter { it }).first()
    }
}

/** 同意隐私说明并走完引导后才返回；还没读到结果时继续等 */
internal suspend fun awaitStartupSetup(disclaimerAccepted: Flow<Boolean?>, onboardingCompleted: Flow<Boolean?>) {
    combine(disclaimerAccepted, onboardingCompleted) { accepted, completed ->
        accepted == true && completed == true
    }.first { it }
}

internal data class YouTubeAuthWarmUpKey(
    val authorization: String,
    val xGoogAuthUser: String,
    val origin: String,
    val userAgent: String
)

/** 换了登录才算变化，没登录时为 null：YouTube 随手发的匿名 Cookie 不用清缓存，也不用重新预热 */
internal fun YouTubeAuthBundle.toWarmUpKey(): YouTubeAuthWarmUpKey? {
    val normalized = normalized()
    if (!normalized.hasEffectiveAuth()) return null
    return YouTubeAuthWarmUpKey(
        authorization = normalized.authorization,
        xGoogAuthUser = normalized.xGoogAuthUser,
        origin = normalized.origin,
        userAgent = normalized.userAgent
    )
}
