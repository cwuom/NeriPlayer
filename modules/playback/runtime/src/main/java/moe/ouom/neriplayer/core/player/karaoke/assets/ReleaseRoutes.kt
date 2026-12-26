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
internal class ReleaseRoute(val url: HttpUrl, val proxy: GitHubProxy? = null) {
    /** 用户在请求途中关掉或换掉了这个代理，请求中断不是因为线路不通 */
    @Volatile
    var withdrawn = false
}

/** 用户开启 GitHub 代理后先走代理，都不通再直接连；没有开启时只有直接连 */
internal class ReleaseRoutes(private val proxies: Flow<List<GitHubProxy>>) {
    // 刚走通的代理排到最前，后面的文件不必把不通的再等一遍
    @Volatile
    private var working: GitHubProxy? = null

    /** @throws KaraokeInstallException 都不通时是 GitHub 自己给的原因，代理说没有或者给错内容不算数 */
    suspend fun <T> firstWorking(url: String, request: suspend (ReleaseRoute) -> T): T {
        val address = url.toHttpUrl()
        val failed = HashSet<GitHubProxy>()
        while (true) {
            // 每次都重新读取：下载期间用户可能关掉或换掉了代理
            val proxy = proxies.first().sortedByDescending { it == working }.firstOrNull { it !in failed }
            val route = ReleaseRoute(proxy?.wrap(address) ?: address, proxy)
            try {
                return request(route).also { working = proxy }
            } catch (error: KaraokeInstallException) {
                // 本机写不进文件，换线路也没有用
                if (error.failure == KaraokeInstallFailure.STORAGE) throw error
                if (proxy == null) {
                    // 直接连的时候用户可能刚开启代理，那就再走代理试试
                    if (failed.containsAll(proxies.first())) throw error
                    continue
                }
                NPLogger.w(TAG, "proxy failed: host=${proxy.host}, reason=${error.failure}")
                // 用户自己关掉的不算不通，马上又开启时还能接着用
                if (!route.withdrawn) failed += proxy
                if (working == proxy) working = null
            }
        }
    }

    /** 用户关掉或换掉这个代理时返回；直接连接的不受影响 */
    suspend fun awaitWithdrawal(route: ReleaseRoute) {
        if (route.proxy == null) awaitCancellation()
        proxies.first { route.proxy !in it }
        route.withdrawn = true
    }
}
