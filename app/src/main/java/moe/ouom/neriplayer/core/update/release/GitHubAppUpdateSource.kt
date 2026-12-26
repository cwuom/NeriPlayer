package moe.ouom.neriplayer.core.update.release

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.route.GitHubAccess
import moe.ouom.neriplayer.core.update.route.GitHubEndpoint
import moe.ouom.neriplayer.core.update.route.isRateLimited
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.network.http.awaitResponse
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8

internal fun interface AppUpdateSource {
    suspend fun fetch(channel: AppUpdateChannel): AppUpdateFeedSnapshot
}

/** ci-build 还没发布时的兜底：读 master 最近一次成功且产物未过期的 CI 运行 */
internal fun interface AppUpdateCiRunSource {
    suspend fun latestSuccessfulRun(): GitHubWorkflowRun?
}

/**
 * Reads the public release feed of the repository. Only the release list goes through the
 * rate-limited REST API; metadata files are plain release asset downloads.
 */
internal class GitHubAppUpdateSource(
    client: OkHttpClient,
    private val userAgent: String,
    private val apiBase: HttpUrl = "https://api.github.com/".toHttpUrl(),
    private val repository: String = DEFAULT_REPOSITORY,
    private val access: GitHubAccess = GitHubAccess()
) : AppUpdateSource, AppUpdateCiRunSource {
    // 直连被挡时可能一直没有回应，后面还有线路就早点放弃；代理连得上但往往要好几秒才开始返回；刚走通过的和最后一条等得最久
    private val directClient = client.newBuilder().callTimeout(DIRECT_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    private val proxyClient = client.newBuilder().callTimeout(PROXY_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    private val patientClient = client.newBuilder().callTimeout(PATIENT_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()

    private fun clientFor(endpoint: GitHubEndpoint): OkHttpClient = when {
        endpoint.isWorthWaiting -> patientClient
        endpoint.isProxied -> proxyClient
        else -> directClient
    }

    override suspend fun fetch(channel: AppUpdateChannel): AppUpdateFeedSnapshot {
        val release = when (channel) {
            AppUpdateChannel.Release -> releaseOrNull("releases/latest")
            AppUpdateChannel.Nightly -> AppUpdateResolver.pickNightly(
                apiJson("releases?per_page=$NIGHTLY_PAGE_SIZE", ListSerializer(GitHubRelease.serializer())) { releases, endpoint ->
                    releases.map { locate(it, endpoint) }
                }.orEmpty()
            )
            AppUpdateChannel.Ci -> releaseOrNull("releases/tags/${AppUpdateFeed.CI_TAG}")
        } ?: throw AppUpdateException(AppUpdateError.NoRelease)
        val metadataAsset = release.asset(AppUpdateFeed.METADATA_ASSET)
            ?: throw AppUpdateException(AppUpdateError.InvalidMetadata, "Release has no build metadata")
        val metadata = assetJson(release, metadataAsset, BuildMetadata.serializer())
        return AppUpdateFeedSnapshot(release, metadata, deltaManifest(release))
    }

    override suspend fun latestSuccessfulRun(): GitHubWorkflowRun? {
        val runs = apiJson(
            "actions/workflows/${AppUpdateFeed.CI_WORKFLOW}/runs?branch=${AppUpdateFeed.CI_BRANCH}" +
                "&event=push&status=success&per_page=$CI_RUN_PAGE_SIZE",
            GitHubWorkflowRuns.serializer()
        ) { found, endpoint ->
            if (endpoint.isProxied) found.copy(runs = found.runs.map { it.copy(htmlUrl = "$webBase/actions/runs/${it.id}") }) else found
        }?.runs.orEmpty()
        // 产物 90 天后过期，跳过已经没有安装包可下的运行
        return runs.firstOrNull { run ->
            apiJson("actions/runs/${run.id}/artifacts", GitHubArtifacts.serializer())
                ?.artifacts.orEmpty()
                .any { it.name == AppUpdateFeed.CI_APK_ARTIFACT && !it.expired }
        }
    }

    private suspend fun releaseOrNull(path: String): GitHubRelease? =
        apiJson(path, GitHubRelease.serializer(), ::locate)

    /**
     * 补上接口下载地址。经代理拿到的发布信息可能被改过：文件只认本仓库的发布地址，
     * 发布页地址自己拼，不使用代理给的链接
     */
    private fun locate(release: GitHubRelease, endpoint: GitHubEndpoint): GitHubRelease {
        val assets = release.assets.mapNotNull { asset ->
            val url = if (endpoint.isProxied) ownDownloadUrl(asset.downloadUrl) else asset.downloadUrl
            url?.let { asset.copy(downloadUrl = it, apiUrl = assetApiUrl(asset)) }
        }
        val page = if (endpoint.isProxied) releasePageUrl(release.tagName) else release.htmlUrl
        return release.copy(assets = assets, htmlUrl = page, relayed = endpoint.isProxied)
    }

    /** 有的代理会把自己的地址加在下载链接前面 */
    private fun ownDownloadUrl(url: String): String? {
        val start = url.indexOf("$webBase/releases/download/")
        return if (start < 0) null else url.substring(start)
    }

    private fun assetApiUrl(asset: GitHubReleaseAsset): String? =
        if (asset.id > 0) apiBase.resolve("repos/$repository/releases/assets/${asset.id}")?.toString() else null

    private fun releasePageUrl(tag: String): String =
        "$webBase/releases/tag/".toHttpUrl().newBuilder().addPathSegment(tag).build().toString()

    /** 增量清单只是下载优化：读不到或者等太久，就照常提供完整安装包 */
    private suspend fun deltaManifest(release: GitHubRelease): DeltaManifest? {
        val asset = release.asset(AppUpdateFeed.DELTA_MANIFEST_ASSET) ?: return null
        return try {
            withContext(Dispatchers.Default) {
                withTimeoutOrNull(PATIENT_TIMEOUT_SECONDS.seconds) { assetJson(release, asset, DeltaManifest.serializer()) }
            }
        } catch (error: AppUpdateException) {
            NPLogger.w(TAG, "增量清单不可用，回退完整安装包: ${release.tagName}", error)
            null
        }
    }

    private suspend fun <T> apiJson(
        path: String,
        strategy: DeserializationStrategy<T>,
        refine: (T, GitHubEndpoint) -> T = { value, _ -> value }
    ): T? {
        val url = apiBase.resolve("repos/$repository/$path") ?: error("Invalid GitHub API path: $path")
        return access.api(url) { endpoint ->
            val request = endpoint.request(userAgent)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
                .build()
            val body = execute(endpoint, request) { response ->
                when {
                    response.code != 404 || !isGitHubAnswer(response, endpoint) -> readBody(response)
                    // 代理说没有时再问问别的代理，GitHub 自己说没有就不用问了
                    endpoint.isProxied -> throw AppUpdateException(AppUpdateError.NoRelease)
                    else -> null
                }
            }
            body?.let { refine(decode(it, strategy), endpoint) }
        }
    }

    /** 代理不支持接口时常回一个 404 网页，那不代表 GitHub 上没有这个版本 */
    private fun isGitHubAnswer(response: Response, endpoint: GitHubEndpoint): Boolean =
        !endpoint.isProxied || response.body.contentType()?.subtype == "json"

    private suspend fun <T> assetJson(
        release: GitHubRelease,
        asset: GitHubReleaseAsset,
        strategy: DeserializationStrategy<T>
    ): T {
        // 发布信息直接来自 GitHub 却没有摘要时，代理给的内容无从核对
        val allowsProxy = release.relayed || asset.sha256 != null
        return access.file(asset.downloadUrl, asset.apiUrl, allowsProxy) { endpoint ->
            val body = execute(endpoint, endpoint.request(userAgent).build()) { response ->
                // 滚动发布替换文件后旧地址会 404：是发布信息过期了，不是网络不通
                if (response.code == 404) throw AppUpdateException(AppUpdateError.InvalidMetadata, "${asset.name} is no longer published")
                readBody(response)
            }
            // 滚动发布的文件会被替换，代理缓存里的旧文件也会在这里被挡下
            if (endpoint.isProxied && !asset.matches(body)) {
                throw AppUpdateException(AppUpdateError.Verification, "${asset.name} does not match its digest")
            }
            decode(body, strategy)
        }
    }

    private val GitHubReleaseAsset.sha256: String? get() = digest?.removePrefix(SHA256_PREFIX)?.takeIf { it != digest }

    private fun GitHubReleaseAsset.matches(body: String): Boolean {
        val expected = sha256 ?: return true
        return body.encodeUtf8().sha256().hex().equals(expected, ignoreCase = true)
    }

    private suspend fun <T> execute(endpoint: GitHubEndpoint, request: Request, transform: (Response) -> T): T = try {
        clientFor(endpoint).newCall(request).awaitResponse(transform)
    } catch (error: AppUpdateException) {
        throw error
    } catch (error: IOException) {
        throw AppUpdateException(AppUpdateError.Network, error.message, error)
    }

    private fun readBody(response: Response): String {
        if (response.isRateLimited()) throw AppUpdateException(AppUpdateError.RateLimited)
        if (!response.isSuccessful) {
            throw AppUpdateException(AppUpdateError.Network, "HTTP ${response.code} for ${response.request.url.encodedPath}")
        }
        val length = response.body.contentLength()
        if (length > MAX_JSON_BYTES) throw AppUpdateException(AppUpdateError.InvalidMetadata, "Response is too large")
        val source = response.body.source()
        // 不信任 Content-Length，读到上限仍未结束就拒绝
        if (source.request(MAX_JSON_BYTES + 1L)) {
            throw AppUpdateException(AppUpdateError.InvalidMetadata, "Response is too large")
        }
        return source.readUtf8()
    }

    private fun <T> decode(body: String, strategy: DeserializationStrategy<T>): T = try {
        AppUpdateFeed.json.decodeFromString(strategy, body)
    } catch (error: SerializationException) {
        throw AppUpdateException(AppUpdateError.InvalidMetadata, error.message, error)
    } catch (error: IllegalArgumentException) {
        throw AppUpdateException(AppUpdateError.InvalidMetadata, error.message, error)
    }

    private val webBase: String get() = "https://github.com/$repository"

    companion object {
        const val DEFAULT_REPOSITORY = "cwuom/NeriPlayer"
        private const val GITHUB_API_VERSION = "2022-11-28"
        private const val NIGHTLY_PAGE_SIZE = 20
        private const val CI_RUN_PAGE_SIZE = 3
        private const val MAX_JSON_BYTES = 4 shl 20
        private const val DIRECT_TIMEOUT_SECONDS = 8L
        private const val PROXY_TIMEOUT_SECONDS = 12L
        private const val PATIENT_TIMEOUT_SECONDS = 20L
        private const val SHA256_PREFIX = "sha256:"
        private const val TAG = "AppUpdate"
    }
}
