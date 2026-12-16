package moe.ouom.neriplayer.core.update.release

import java.io.IOException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.network.http.awaitResponse
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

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
    private val client: OkHttpClient,
    private val userAgent: String,
    private val apiBase: HttpUrl = "https://api.github.com/".toHttpUrl(),
    private val repository: String = DEFAULT_REPOSITORY
) : AppUpdateSource, AppUpdateCiRunSource {

    override suspend fun fetch(channel: AppUpdateChannel): AppUpdateFeedSnapshot {
        val release = when (channel) {
            AppUpdateChannel.Release -> releaseOrNull("releases/latest")
            AppUpdateChannel.Nightly -> AppUpdateResolver.pickNightly(
                apiJson("releases?per_page=$NIGHTLY_PAGE_SIZE", ListSerializer(GitHubRelease.serializer())).orEmpty()
            )
            AppUpdateChannel.Ci -> releaseOrNull("releases/tags/${AppUpdateFeed.CI_TAG}")
        } ?: throw AppUpdateException(AppUpdateError.NoRelease)
        val metadataAsset = release.asset(AppUpdateFeed.METADATA_ASSET)
            ?: throw AppUpdateException(AppUpdateError.InvalidMetadata, "Release has no build metadata")
        val metadata = assetJson(metadataAsset.downloadUrl, BuildMetadata.serializer())
        return AppUpdateFeedSnapshot(release, metadata, deltaManifest(release))
    }

    override suspend fun latestSuccessfulRun(): GitHubWorkflowRun? {
        val runs = apiJson(
            "actions/workflows/${AppUpdateFeed.CI_WORKFLOW}/runs?branch=${AppUpdateFeed.CI_BRANCH}" +
                "&event=push&status=success&per_page=$CI_RUN_PAGE_SIZE",
            GitHubWorkflowRuns.serializer()
        )?.runs.orEmpty()
        // 产物 90 天后过期，跳过已经没有安装包可下的运行
        return runs.firstOrNull { run ->
            apiJson("actions/runs/${run.id}/artifacts", GitHubArtifacts.serializer())
                ?.artifacts.orEmpty()
                .any { it.name == AppUpdateFeed.CI_APK_ARTIFACT && !it.expired }
        }
    }

    private suspend fun releaseOrNull(path: String): GitHubRelease? =
        apiJson(path, GitHubRelease.serializer())

    /** 增量清单只是下载优化：读不到时照常提供完整安装包 */
    private suspend fun deltaManifest(release: GitHubRelease): DeltaManifest? {
        val asset = release.asset(AppUpdateFeed.DELTA_MANIFEST_ASSET) ?: return null
        return try {
            assetJson(asset.downloadUrl, DeltaManifest.serializer())
        } catch (error: AppUpdateException) {
            NPLogger.w(TAG, "增量清单不可用，回退完整安装包: ${release.tagName}", error)
            null
        }
    }

    private suspend fun <T> apiJson(path: String, strategy: DeserializationStrategy<T>): T? {
        val url = apiBase.resolve("repos/$repository/$path") ?: error("Invalid GitHub API path: $path")
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
            .header("User-Agent", userAgent)
            .build()
        val body = execute(request) { response ->
            if (response.code == 404) null else readBody(response)
        } ?: return null
        return decode(body, strategy)
    }

    private suspend fun <T> assetJson(url: String, strategy: DeserializationStrategy<T>): T {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).build()
        val body = execute(request, ::readBody)
        return decode(body, strategy)
    }

    private suspend fun <T> execute(request: Request, transform: (Response) -> T): T = try {
        client.newCall(request).awaitResponse(transform)
    } catch (error: AppUpdateException) {
        throw error
    } catch (error: IOException) {
        throw AppUpdateException(AppUpdateError.Network, error.message, error)
    }

    private fun readBody(response: Response): String {
        if (isRateLimited(response)) throw AppUpdateException(AppUpdateError.RateLimited)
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

    private fun isRateLimited(response: Response): Boolean =
        response.code == 429 || response.code == 403 && response.header("x-ratelimit-remaining") == "0"

    private fun <T> decode(body: String, strategy: DeserializationStrategy<T>): T = try {
        AppUpdateFeed.json.decodeFromString(strategy, body)
    } catch (error: SerializationException) {
        throw AppUpdateException(AppUpdateError.InvalidMetadata, error.message, error)
    } catch (error: IllegalArgumentException) {
        throw AppUpdateException(AppUpdateError.InvalidMetadata, error.message, error)
    }

    companion object {
        const val DEFAULT_REPOSITORY = "cwuom/NeriPlayer"
        private const val GITHUB_API_VERSION = "2022-11-28"
        private const val NIGHTLY_PAGE_SIZE = 20
        private const val CI_RUN_PAGE_SIZE = 3
        private const val MAX_JSON_BYTES = 4 shl 20
        private const val TAG = "AppUpdate"
    }
}
