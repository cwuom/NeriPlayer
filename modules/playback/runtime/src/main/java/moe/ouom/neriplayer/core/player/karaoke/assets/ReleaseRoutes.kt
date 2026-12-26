package moe.ouom.neriplayer.core.player.karaoke.assets

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

private const val TAG = "ModelDownload"

/** 取发布文件的一条线路；[proxy] 为空时直接从 GitHub 取 */
internal class ReleaseRoute(val url: HttpUrl, val proxy: GitHubProxy? = null)

/** 用户开启 GitHub 代理后先走代理，都不通再直接连；没有开启时只有直接连 */
internal class ReleaseRoutes(private val proxies: Flow<List<GitHubProxy>>) {
    // 刚走通的线路排到最前，后面的文件不必把不通的再等一遍
    @Volatile
    private var working: ReleaseRoute? = null

    /** @throws KaraokeInstallException 都不通时是 GitHub 自己给的原因，代理说没有或者给错内容不算数 */
    suspend fun <T> firstWorking(url: String, request: suspend (ReleaseRoute) -> T): T {
        val address = url.toHttpUrl()
        val routes = proxies.first().map { ReleaseRoute(it.wrap(address), it) } + ReleaseRoute(address)
        var refused: KaraokeInstallException? = null
        for (route in routes.sortedByDescending(::isWorking)) {
            // 下载期间用户可能已经关掉或换掉了代理
            if (!isAllowed(route)) continue
            try {
                return request(route).also { working = route }
            } catch (error: KaraokeInstallException) {
                // 本机写不进文件，换线路也没有用
                if (error.failure == KaraokeInstallFailure.STORAGE) throw error
                NPLogger.w(TAG, "route failed: host=${route.url.host}, proxied=${route.proxy != null}, reason=${error.failure}")
                if (isWorking(route)) working = null
                if (route.proxy == null) refused = error
            }
        }
        throw checkNotNull(refused)
    }

    /** 用户关掉或换掉这个代理时返回；直接连接的不受影响 */
    suspend fun awaitWithdrawal(route: ReleaseRoute) {
        if (route.proxy == null) awaitCancellation()
        proxies.first { route.proxy !in it }
    }

    private suspend fun isAllowed(route: ReleaseRoute): Boolean = route.proxy == null || route.proxy in proxies.first()

    private fun isWorking(route: ReleaseRoute): Boolean = working.let { it != null && it.proxy == route.proxy }
}
