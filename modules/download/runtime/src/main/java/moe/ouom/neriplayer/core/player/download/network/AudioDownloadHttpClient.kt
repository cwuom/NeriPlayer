package moe.ouom.neriplayer.core.player.download.network

import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import okhttp3.Dispatcher

private const val DOWNLOAD_CLIENT_MAX_REQUESTS = 24
private const val DOWNLOAD_CLIENT_MAX_REQUESTS_PER_HOST = 12
private const val DOWNLOAD_CLIENT_CONNECT_TIMEOUT_MS = 20_000L
private const val DOWNLOAD_CLIENT_READ_TIMEOUT_MS = 45_000L
private const val DOWNLOAD_CLIENT_WRITE_TIMEOUT_MS = 45_000L

internal class AudioDownloadHttpClient {
    val client by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DownloadHosts.environment.sharedOkHttpClient.newBuilder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = DOWNLOAD_CLIENT_MAX_REQUESTS
                    maxRequestsPerHost = DOWNLOAD_CLIENT_MAX_REQUESTS_PER_HOST
                }
            )
            .connectTimeout(DOWNLOAD_CLIENT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(DOWNLOAD_CLIENT_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(DOWNLOAD_CLIENT_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    internal fun evictDownloadConnections() {
        runCatching {
            client.connectionPool.evictAll()
        }
    }
}
