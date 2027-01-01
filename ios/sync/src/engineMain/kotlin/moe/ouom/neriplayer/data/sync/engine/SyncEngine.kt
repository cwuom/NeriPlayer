package moe.ouom.neriplayer.data.sync.engine

import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.api.sync.github.GitHubApiClient
import moe.ouom.neriplayer.api.sync.github.GitHubApiException
import moe.ouom.neriplayer.api.sync.github.GitHubFileNotFoundException
import moe.ouom.neriplayer.api.sync.github.GitHubRateLimitException
import moe.ouom.neriplayer.api.sync.github.TokenExpiredException
import moe.ouom.neriplayer.api.sync.webdav.WebDavAccessDeniedException
import moe.ouom.neriplayer.api.sync.webdav.WebDavApiClient
import moe.ouom.neriplayer.api.sync.webdav.WebDavAuthException
import moe.ouom.neriplayer.api.sync.webdav.WebDavDirectoryNotFoundException
import moe.ouom.neriplayer.api.sync.webdav.WebDavNotDirectoryException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncSystemPlaylist
import moe.ouom.neriplayer.data.sync.archive.SyncArchiveRepository
import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.github.GitHubSyncBackend
import moe.ouom.neriplayer.data.sync.host.SyncProtocolUpgradeRepository
import moe.ouom.neriplayer.data.sync.mapping.stats.SyncPlaybackStatMapping
import moe.ouom.neriplayer.data.sync.merge.engine.SyncDataMerger
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.data.sync.policy.isLocalMediaUri
import moe.ouom.neriplayer.data.sync.remote.SyncRemoteSnapshotDecoder
import moe.ouom.neriplayer.data.sync.runtime.SyncBackend
import moe.ouom.neriplayer.data.sync.runtime.SyncLocalDataStore
import moe.ouom.neriplayer.data.sync.runtime.SyncProtocolUpgradeRequiredException
import moe.ouom.neriplayer.data.sync.runtime.SyncSession
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.sanitize.SyncDataSanitizer
import moe.ouom.neriplayer.data.sync.sanitize.SyncSanitizationHost
import moe.ouom.neriplayer.data.sync.store.SyncSecrets
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.webdav.WebDavStorage
import moe.ouom.neriplayer.data.sync.webdav.WebDavSyncBackend
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import okhttp3.OkHttpClient

/** 界面按原因给出提示，原文只写进日志 */
enum class SyncProblem { NOT_CONFIGURED, SIGN_IN_FAILED, PUBLIC_REPOSITORY, ACCESS_DENIED, NOT_FOUND, OFFLINE, RATE_LIMITED, OLD_FORMAT, BUSY, UNKNOWN }

class SyncFailure(val problem: SyncProblem, message: String, cause: Throwable? = null) : IOException(message, cause)

/** 两端的系统歌单靠固定编号对应，名字只在编号缺失的旧数据里才参与判断 */
object SyncSystemPlaylists {
    const val FAVORITES_ID = -1001L
    const val LOCAL_FILES_ID = -1002L
    private val favoriteNames = setOf("我喜欢的音乐", "My Favorite Music")
    private val localFileNames = setOf("本地文件", "Local Files")

    /** 很早的版本给系统歌单用过别的负数编号，那时靠名字认 */
    fun isFavorites(id: Long, name: String): Boolean = resolve(id, name)?.id == FAVORITES_ID

    fun isReservedName(name: String): Boolean = name.trim().let { it.matchesAny(favoriteNames) || it.matchesAny(localFileNames) }

    internal fun isLocalFilesName(name: String?): Boolean = name != null && name.matchesAny(localFileNames)

    internal fun resolve(id: Long, name: String): SyncSystemPlaylist? = when {
        id == FAVORITES_ID || (id < 0 && name.matchesAny(favoriteNames)) -> SyncSystemPlaylist(FAVORITES_ID, favoriteNames.first())
        id == LOCAL_FILES_ID || (id < 0 && name.matchesAny(localFileNames)) -> SyncSystemPlaylist(LOCAL_FILES_ID, localFileNames.first())
        else -> null
    }

    private fun String.matchesAny(names: Set<String>): Boolean = names.any { it.equals(this, ignoreCase = true) }
}

private object SanitizationHost : SyncSanitizationHost {
    override val localFilesPlaylistId = SyncSystemPlaylists.LOCAL_FILES_ID
    override fun systemPlaylist(id: Long, name: String): SyncSystemPlaylist? = SyncSystemPlaylists.resolve(id, name)
    override fun isLocalSong(album: String?, mediaUri: String?, albumId: Long): Boolean = isLocalMediaUri(mediaUri) ||
        (mediaUri.isNullOrBlank() && albumId == 0L && (album == "__local_files__" || SyncSystemPlaylists.isLocalFilesName(album)))
    override fun sanitizeMediaUri(mediaUri: String?): String? = mediaUri?.takeUnless { isLocalMediaUri(it) }
}

private object MergeHost : SyncMergeHost {
    override val favoritesPlaylistId = SyncSystemPlaylists.FAVORITES_ID
    override val mergeSuccessMessage = "Merged"
    override val initialUploadMessage = "Uploaded"
    override fun systemPlaylist(id: Long, name: String): SyncSystemPlaylist? = SyncSystemPlaylists.resolve(id, name)
    override fun localRenameMessage(name: String): String = name
    override fun remoteRenameMessage(name: String): String = name
}

/** 把本地曲库和一个远端合并一次。合并规则、归档格式和传输都与安卓是同一份代码 */
class SyncEngine private constructor(
    stateDirectory: File,
    private val cacheDirectory: File,
    secrets: SyncSecrets,
    private val local: SyncLocalDataStore,
    private val client: OkHttpClient,
    private val gitHubAddress: String
) {
    constructor(statePath: String, cachePath: String, secrets: SyncSecrets, local: SyncLocalDataStore, gitHubAddress: String = "https://api.github.com") :
        this(File(statePath), File(cachePath), secrets, local, TrafficCount.client(TrafficSource.SYNC).build(), gitHubAddress)

    /** 统计先写进临时文件再合并，几万行也不占内存 */
    companion object {
        fun datasetStore(cachePath: String): SyncPlaybackDatasetStore = FileSyncPlaybackDatasetStore(File(cachePath, "snapshot"))
    }

    val github = SecureTokenStorage(stateDirectory, secrets)
    val webDav = WebDavStorage(stateDirectory, secrets)

    /** [isRequested] 是用户自己点的：本机没跟上时当场再来，不等下一次自动同步 */
    suspend fun syncGitHub(isRequested: Boolean = false): Result<SyncResult> = explained {
        requireVetted()
        run("github".takeIf { isRequested }, ::createGitHubBackend).getOrThrow()
    }

    suspend fun syncWebDav(isRequested: Boolean = false): Result<SyncResult> = run("webdav".takeIf { isRequested }, ::createWebDavBackend)

    /** 上一次查出来是公开的那个仓库和当时的令牌，用户答应的是它 */
    @Volatile
    private var askedPublic: Pair<String, String>? = null

    /**
     * 建好仓库再保存；仓库已经存在就直接用，另一台设备可能刚建过。
     *
     * 公开的仓库谁都能看，先拒绝一次，用户说了可以、再带着 [allowsPublic] 来才用。中间换过令牌或仓库名的要重新问。
     *
     * 服务器认了才轮到 [commit] 来存，等服务器的时候不占着别的同步
     */
    suspend fun connectGitHub(
        token: String, repository: String, allowsPublic: Boolean = false, commit: suspend (save: () -> Unit) -> Unit = { it() }
    ): Result<Unit> = explained {
        val asked = token to repository
        val isAgreed = allowsPublic && askedPublic == asked
        askedPublic = null
        val api = gitHubClient(token)
        val owner = api.validateToken().getOrThrow()
        val existing = api.checkRepository(owner, repository).getOrElse { error ->
            if (error is GitHubFileNotFoundException || (error as? GitHubApiException)?.statusCode == 404) null else throw error
        }
        currentCoroutineContext().ensureActive()
        val target = existing ?: api.createRepository(repository).getOrThrow()
        if (!target.isPrivate && !isAgreed) {
            askedPublic = asked
            throw SyncFailure(SyncProblem.PUBLIC_REPOSITORY, "The repository is public")
        }
        currentCoroutineContext().ensureActive()
        commit { github.save(target.owner, target.name, token, isVetted = true) }
    }

    /** [connectGitHub] 里那一问，从备份恢复来的没有经过。公开的等用户答应，问不到就先不同步，不能先把曲库传上去 */
    private suspend fun requireVetted() {
        val owner = github.getRepoOwner()
        val repository = github.getRepoName()
        val token = github.getToken()
        if (github.isVetted() || owner.isNullOrBlank() || repository.isNullOrBlank() || token.isNullOrBlank()) return
        val found = gitHubClient(token).checkRepository(owner, repository).getOrElse { error ->
            throw if ((error as? GitHubApiException)?.statusCode == 404) SyncFailure(SyncProblem.NOT_FOUND, "The repository is gone", error) else error
        }
        if (!found.isPrivate) throw SyncFailure(SyncProblem.PUBLIC_REPOSITORY, "The repository is public")
        github.vet(owner, repository)
    }

    suspend fun connectWebDav(
        serverUrl: String, basePath: String, username: String, password: String, commit: suspend (save: () -> Unit) -> Unit = { it() }
    ): Result<Unit> = explained {
        try {
            WebDavApiClient.buildRemoteFileUrl(serverUrl.trim(), basePath.trim())
        } catch (error: IllegalArgumentException) {
            throw SyncFailure(SyncProblem.NOT_FOUND, "Invalid WebDAV address", error)
        }
        webDavClient(username, password).validateConnection(serverUrl.trim(), basePath.trim()).getOrThrow()
        currentCoroutineContext().ensureActive()
        commit { webDav.save(serverUrl, basePath, username, password) }
    }

    private suspend fun <T> run(requestedTarget: String?, backend: () -> SyncBackend<T>): Result<SyncResult> = explained {
        val session = SyncSession(
            local = local,
            merger = SyncDataMerger(MergeHost),
            datasetStore = FileSyncPlaybackDatasetStore(File(cacheDirectory, "merge")),
            noChangeMessage = "No change",
            initialUploadMessage = MergeHost.initialUploadMessage,
            inProgressError = { SyncFailure(SyncProblem.BUSY, "Another sync is running") },
            deferredMessage = "Local data changed during sync",
            requestedTargetId = requestedTarget
        )
        session.execute(backend).getOrThrow()
    }

    private fun createGitHubBackend(): SyncBackend<GitHubSyncBackend.Version> {
        val owner = github.getRepoOwner()
        val repository = github.getRepoName()
        val token = github.getToken()
        if (owner.isNullOrBlank() || repository.isNullOrBlank() || token.isNullOrBlank()) throw notConfigured()
        return GitHubSyncBackend(
            storage = github, apiClient = gitHubClient(token), owner = owner, repo = repository, decoder = decoder(),
            invalidBackup = ::invalidBackup, followUp = {}, archive = archive("github", "$owner/$repository"),
            authorizeLegacyMigration = ::refuseOldFormat, currentProtocolObserved = ::requireCurrentFormat
        )
    }

    private fun createWebDavBackend(): SyncBackend<WebDavSyncBackend.Version> {
        val server = webDav.getServerUrl()
        val username = webDav.getUsername()
        val password = webDav.getPassword()
        if (server.isNullOrBlank() || username.isNullOrBlank() || password.isNullOrBlank()) throw notConfigured()
        val remoteUrl = WebDavApiClient.buildRemoteFileUrl(server, webDav.getBasePath())
        return WebDavSyncBackend(
            webDavStorage = webDav, apiClient = webDavClient(username, password), remoteUrl = remoteUrl, decoder = decoder(),
            invalidBackup = ::invalidBackup, followUp = {}, archive = archive("webdav", remoteUrl),
            authorizeLegacyMigration = ::refuseOldFormat, currentProtocolObserved = ::requireCurrentFormat
        )
    }

    private fun archive(provider: String, identity: String): SyncArchiveRepository {
        val namespace = WebDavApiClient.calculateFingerprint(identity.toByteArray(Charsets.UTF_8))
        return SyncArchiveRepository(File(cacheDirectory, "$provider/$namespace"))
    }

    private fun decoder(): SyncRemoteSnapshotDecoder {
        val sanitizer = SyncDataSanitizer(SanitizationHost)
        return SyncRemoteSnapshotDecoder(
            sanitizer = { data -> sanitizer.sanitize(SyncSongLyricMergePolicy.prepareLegacy(data)) },
            sanitizeTrack = { SyncPlaybackStatMapping.sanitize(it, SanitizationHost) },
            sanitizeBucket = { SyncPlaybackStatMapping.sanitize(it, SanitizationHost) }
        )
    }

    private fun gitHubClient(token: String) =
        GitHubApiClient(token, client, "GitHub token was rejected", gitHubAddress, checkpointDirectory = File(cacheDirectory, "github-staging"))

    private fun webDavClient(username: String, password: String) =
        WebDavApiClient(username, password, client, authFailureMessage = "WebDAV sign-in was rejected")

    private fun notConfigured() = SyncFailure(SyncProblem.NOT_CONFIGURED, "Sync is not configured")

    private fun invalidBackup(): Exception = SyncFailure(SyncProblem.UNKNOWN, "The remote sync data is damaged")

    private suspend fun refuseOldFormat(@Suppress("UNUSED_PARAMETER") content: ByteArray): Unit =
        throw SyncFailure(SyncProblem.OLD_FORMAT, "The remote uses an older sync format")

    private suspend fun requireCurrentFormat(version: Int) {
        if (version != SyncProtocolUpgradeRepository.CURRENT_PROTOCOL_VERSION) refuseOldFormat(ByteArray(0))
    }

    private suspend fun <T> explained(action: suspend () -> T): Result<T> = try {
        Result.success(action())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w("SyncEngine", "Sync stopped", error)
        Result.failure(error as? SyncFailure ?: SyncFailure(problemOf(error), error.message ?: "Sync failed", error))
    }

    private fun problemOf(error: Exception): SyncProblem = when (error) {
        is TokenExpiredException, is WebDavAuthException -> SyncProblem.SIGN_IN_FAILED
        is WebDavAccessDeniedException -> SyncProblem.ACCESS_DENIED
        is WebDavDirectoryNotFoundException, is WebDavNotDirectoryException, is GitHubFileNotFoundException -> SyncProblem.NOT_FOUND
        is GitHubRateLimitException -> SyncProblem.RATE_LIMITED
        is SyncProtocolUpgradeRequiredException -> SyncProblem.OLD_FORMAT
        is UnknownHostException, is ConnectException, is SocketTimeoutException -> SyncProblem.OFFLINE
        else -> SyncProblem.UNKNOWN
    }
}
