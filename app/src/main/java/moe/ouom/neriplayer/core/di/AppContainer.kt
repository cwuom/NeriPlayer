package moe.ouom.neriplayer.core.di

import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.storage.source.lyricsCacheDirectory
import moe.ouom.neriplayer.data.local.podcast.PodcastReadStateRepository
import moe.ouom.neriplayer.data.local.playlist.MovedLocalSongsNotice
import moe.ouom.neriplayer.data.local.playlist.NeteaseLibraryCopies
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.platform.autoeq.AutoEqRepository
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

import moe.ouom.neriplayer.platform.subsonic.api.SubsonicResourceInterceptor

import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient

import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.di/AppContainer
 * Created: 2025/8/19
 */

import moe.ouom.neriplayer.platform.youtube.api.auth.hasEffectiveAuth
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.platform.netease.api.auth.NeteaseYdDeviceTokenProvider
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import moe.ouom.neriplayer.data.settings.toYouTubeContentPreferences
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.BiliClientAudioDataSource
import moe.ouom.neriplayer.platform.bilibili.playback.BiliPlaybackRepository
import moe.ouom.neriplayer.platform.bilibili.skip.sponsorblock.BiliSponsorBlockRepository
import moe.ouom.neriplayer.platform.lyrics.api.client.AmllTtmlClient
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.KugouLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.LrcLibLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.QQMusicLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.api.client.KugouLyricsClient
import moe.ouom.neriplayer.platform.lyrics.api.client.LrcLibClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.platform.search.api.client.CloudMusicSearchApi
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi
import moe.ouom.neriplayer.platform.lyrics.search.SearchManager
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import moe.ouom.neriplayer.platform.youtube.api.protocol.YouTubeCatalogSource
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeAccountProfileClient
import moe.ouom.neriplayer.platform.youtube.repository.YouTubeMusicPlaybackRepository
import moe.ouom.neriplayer.platform.youtube.api.transport.range.YouTubeGoogleVideoRangeSupport
import moe.ouom.neriplayer.network.http.RedirectTargetReuseInterceptor
import moe.ouom.neriplayer.platform.youtube.api.bootstrap.YouTubePlaybackBootstrapCoordinator
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.mod.AppLxPlatforms
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.AppVisibility
import moe.ouom.neriplayer.core.mod.builtInPlatforms
import moe.ouom.neriplayer.core.mod.isVpnActive
import moe.ouom.neriplayer.core.mod.source.ModCommentRepository
import moe.ouom.neriplayer.mod.audio.ModMedia
import moe.ouom.neriplayer.core.download.favorite.FavoriteAutoDownload
import moe.ouom.neriplayer.core.startup.logging.resubscribeOnFailure
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.startup.app.InstrumentationTestRuntime
import moe.ouom.neriplayer.data.listentogether.ListenTogetherPreferences
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.favorites.ServerFavoriteRecords
import moe.ouom.neriplayer.data.local.playlist.favorites.ServerFavoriteSync
import moe.ouom.neriplayer.data.local.playlist.favorites.SubsonicServerFavorites
import moe.ouom.neriplayer.data.local.playlist.sourcesync.PlaylistSourceSyncManager
import moe.ouom.neriplayer.data.local.playlist.sourcesync.PlaylistSourceSyncRepository
import moe.ouom.neriplayer.data.local.playlist.sourcesync.PlaylistSourceSyncWorkHost
import moe.ouom.neriplayer.data.local.playlist.sourcesync.PlaylistSourceSyncWorkHosts
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryAutoRefresh
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.traffic.hasLikelyInternetAccess
import moe.ouom.neriplayer.platform.bilibili.favorite.BiliFavoriteFolderSourceFetcher
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistSourceFetcher
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.netease.auth.NeteaseCookieRepository
import moe.ouom.neriplayer.network.weblogin.ForegroundWebLoginGuard
import moe.ouom.neriplayer.network.weblogin.WebViewNetworkRoute
import moe.ouom.neriplayer.platform.youtube.auth.YouTubeAuthAutoRefreshManager
import moe.ouom.neriplayer.platform.youtube.auth.hasYouTubeRotationPrerequisites
import moe.ouom.neriplayer.platform.youtube.auth.YouTubeAuthRepository
import moe.ouom.neriplayer.platform.youtube.auth.mergeYouTubeAuthCookieUpdates
import moe.ouom.neriplayer.data.auth.youtube.YouTubeAuthRotationWorker
import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.data.playlist.favorite.NeteasePlaylistFavoriteSync
import moe.ouom.neriplayer.data.playlist.sort.LocalLibrarySortRepository
import moe.ouom.neriplayer.data.playlist.sort.LocalPlaylistSortRepository
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.platform.bilibili.cache.BiliCacheRepositories
import moe.ouom.neriplayer.data.local.platform.bilibili.BiliVideoSkipRepositoryProvider
import moe.ouom.neriplayer.platform.netease.NeteasePlaylistCacheRepository
import moe.ouom.neriplayer.platform.netease.encyclopedia.NeteaseSongEncyclopediaRepository
import moe.ouom.neriplayer.platform.netease.encyclopedia.SongEncyclopediaRepository
import moe.ouom.neriplayer.platform.netease.podcast.NeteaseClientPodcastRequests
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.platform.netease.playmode.NeteasePlaymodeIntelligenceRepository
import moe.ouom.neriplayer.platform.youtube.playlist.YouTubeMusicPlaylistCacheRepository
import moe.ouom.neriplayer.data.playlist.usage.LocalPlaylistPlaybackStatsRepository
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import moe.ouom.neriplayer.data.traffic.TrafficStatsRepository
import moe.ouom.neriplayer.api.ltw.http.ListenTogetherApi
import moe.ouom.neriplayer.data.ltw.ListenTogetherSessionManager
import moe.ouom.neriplayer.api.ltw.ws.ListenTogetherWebSocketClient
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.settings.bootstrap.synchronizeBootstrapSettingsSnapshot
import moe.ouom.neriplayer.data.settings.playback.persistPlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.navigation.synchronizeStartDestinationSnapshot
import moe.ouom.neriplayer.data.settings.bootstrap.readBootstrapSettingsSnapshotSync
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.bootstrap.toBootstrapSettingsSnapshot
import moe.ouom.neriplayer.data.settings.playback.toPlaybackPreferenceSnapshot
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeInnertubeRequestHeaders
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubePageRequestHeaders
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeStreamRequestHeaders
import moe.ouom.neriplayer.platform.youtube.api.transport.isTrustedYouTubeHost
import moe.ouom.neriplayer.platform.youtube.api.transport.isYouTubeGoogleVideoHost
import moe.ouom.neriplayer.platform.youtube.api.transport.isYouTubeInnertubeHost
import moe.ouom.neriplayer.platform.youtube.api.transport.shouldApplyYouTubeRequestAuth
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureDisabledException
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.common.device.deviceDisplayName
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.comments.CommentMemoryCache
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.platform.comments.repository.CommentRepository
import moe.ouom.neriplayer.platform.comments.repository.BiliCommentRepository
import moe.ouom.neriplayer.platform.comments.repository.NeteaseCommentRepository
import moe.ouom.neriplayer.network.proxy.DynamicProxySelector
import moe.ouom.neriplayer.network.proxy.NetworkDns
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.LazyThreadSafetyMode
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRepository
import moe.ouom.neriplayer.network.http.logHttpDiagnostics

private const val SHARED_HTTP_CONNECT_TIMEOUT_MS = 8_000L
private const val SHARED_HTTP_READ_TIMEOUT_MS = 20_000L
private const val SHARED_HTTP_CALL_TIMEOUT_MS = 0L
private const val SHARED_HTTP_MAX_IDLE_CONNECTIONS = 8
private const val SHARED_HTTP_KEEP_ALIVE_MINUTES = 5L

internal fun configureSharedOkHttpClient(
    builder: OkHttpClient.Builder,
    connectionPool: ConnectionPool = ConnectionPool(
        SHARED_HTTP_MAX_IDLE_CONNECTIONS,
        SHARED_HTTP_KEEP_ALIVE_MINUTES,
        TimeUnit.MINUTES
    )
): OkHttpClient.Builder {
    assert(SHARED_HTTP_CONNECT_TIMEOUT_MS > 0L) { "connect timeout must be positive" }
    assert(SHARED_HTTP_READ_TIMEOUT_MS >= SHARED_HTTP_CONNECT_TIMEOUT_MS) {
        "read timeout must not be shorter than connect timeout"
    }
    assert(SHARED_HTTP_CALL_TIMEOUT_MS == 0L) {
        "shared client call timeout must stay disabled"
    }

    return builder
        .addNetworkInterceptor(moe.ouom.neriplayer.platform.bilibili.api.stream.BiliStreamCredentialInterceptor())
        .connectTimeout(SHARED_HTTP_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(SHARED_HTTP_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        // 播放, 同步与 WebSocket 共用此客户端, 不能用总时限截断长请求
        .callTimeout(SHARED_HTTP_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .connectionPool(connectionPool)
        .retryOnConnectionFailure(true)
}

internal fun resolveInitialBypassProxy(
    currentValue: Boolean,
    loadPersistedValue: () -> Boolean
): Boolean = runCatching(loadPersistedValue).getOrDefault(currentValue)

internal data class InitialManagedDownloadSettings(
    val directoryUri: String? = null,
    val directoryLabel: String? = null,
    val fileNameTemplate: String? = null
)

internal fun resolveInitialManagedDownloadSettings(
    currentDirectoryUri: String? = null,
    currentDirectoryLabel: String? = null,
    currentFileNameTemplate: String? = null,
    loadDirectoryUri: () -> String?,
    loadDirectoryLabel: () -> String?,
    loadFileNameTemplate: () -> String?
): InitialManagedDownloadSettings {
    return InitialManagedDownloadSettings(
        directoryUri = runCatching(loadDirectoryUri).getOrDefault(currentDirectoryUri),
        directoryLabel = runCatching(loadDirectoryLabel).getOrDefault(currentDirectoryLabel),
        fileNameTemplate = runCatching(loadFileNameTemplate).getOrDefault(currentFileNameTemplate)
    ).let { resolved ->
        InitialManagedDownloadSettings(
            directoryUri = resolved.directoryUri?.takeIf(String::isNotBlank),
            directoryLabel = resolved.directoryLabel?.takeIf(String::isNotBlank),
            fileNameTemplate = resolved.fileNameTemplate?.takeIf(String::isNotBlank)
        )
    }
}

internal fun <C, F> applyObservedNeteaseCookies(
    cookies: Map<String, String>,
    getClient: () -> C,
    getFavoriteSync: () -> F,
    withCurrentCookiesIfMatches: (Map<String, String>, (Map<String, String>) -> Unit) -> Boolean,
    apply: (C, F, Map<String, String>) -> Unit
) {
    // 客户端首次构造也要读账号，持有账号锁时不能再等待 lazy 初始化
    val client = getClient()
    val favoriteSync = getFavoriteSync()
    withCurrentCookiesIfMatches(cookies) { current -> apply(client, favoriteSync, current) }
}

internal fun handleYouTubeAuthStateChanged(
    bundle: moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle,
    clearBootstrapCache: () -> Unit,
    clearPlaybackAuthBoundCaches: (Boolean) -> Unit,
    evictConnections: () -> Unit,
    youtubeEnabled: Boolean = true,
    warmBootstrapAsync: () -> Unit
) {
    if (!youtubeEnabled) {
        return
    }
    clearBootstrapCache()
    // 只移除旧请求引用, 避免 auth 恢复成功时把当前播放请求自己取消掉
    clearPlaybackAuthBoundCaches(false)
    evictConnections()
    warmYouTubePlaybackIfEnabled(
        youtubeEnabled = youtubeEnabled,
        warmBootstrapAsync = warmBootstrapAsync
    )
}

/**
 * 未登录也要预热
 *
 * bootstrap 和 player.js 这两笔匿名播放照样要付, 而且匿名用户没有任何别的流程会顺带
 * 把它们捂热; 以前卡在登录判断上, 结果最需要预热的那批人反而一次都热不到
 */
internal fun warmYouTubePlaybackIfEnabled(
    youtubeEnabled: Boolean = true,
    backgroundWarmupAllowed: Boolean = !InstrumentationTestRuntime.isActive,
    warmBootstrapAsync: () -> Unit
) {
    if (youtubeEnabled && backgroundWarmupAllowed && !ForegroundWebLoginGuard.isActive) {
        warmBootstrapAsync()
    }
}

/** 同步启动缓存时重读基础设置和启动页，避免延迟的旧发射覆盖新选择 */
internal suspend fun persistStartupSettingsSnapshots(context: Context, preferences: Preferences) {
    synchronizeBootstrapSettingsSnapshot(context)
    persistPlaybackPreferenceSnapshot(context, preferences.toPlaybackPreferenceSnapshot())
    synchronizeStartDestinationSnapshot(context)
}

/** 启动缓存可能是上次没来得及更新的旧值，联网前再看一眼保存的设置 */
internal suspend fun warmIfStillEnabled(savedEnabled: Flow<Boolean>, warmBootstrapAsync: () -> Unit) {
    if (savedEnabled.first()) warmBootstrapAsync()
}

/**
 * 全局依赖容器, 使用 Service Locator 模式管理 App 的单例
 */
object AppContainer {
    private lateinit var application: Application
    @Volatile
    private var initialized = false
    val applicationContext: Application
        get() = application

    internal fun isInitialized(): Boolean = initialized

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var networkRoute: NetworkRoute
    private const val YOUTUBE_DOWNLOAD_PLAYBACK_CALL_TIMEOUT_MS = 20_000L

    val subsonicAccounts by lazy { SubsonicAccounts(application) }
    val subsonicRepository by lazy {
        SubsonicRepository(subsonicAccounts, SubsonicClient(sharedOkHttpClient),
            moe.ouom.neriplayer.platform.subsonic.repository.SubsonicBrowseCache(
                moe.ouom.neriplayer.platform.subsonic.repository.SubsonicBrowseRoomStore(
                    moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRoomStore(
                        moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase.getInstance(application)))))
    }

    // 基础 Repo
    val settingsRepo by lazy { SettingsRepository(application) }
    internal val autoEqRepository by lazy {
        AutoEqRepository(sharedOkHttpClient, application.cacheDir.resolve("autoeq"))
    }
    val listenTogetherPreferences by lazy { ListenTogetherPreferences(application) }
    val neteaseCookieRepo by lazy { NeteaseCookieRepository(application) }
    val biliCookieRepo by lazy { BiliCookieRepository(application) }
    val youtubeAuthRepo by lazy { YouTubeAuthRepository(application) }
    internal val youTubeWarmUp = YouTubeWarmUp()
    internal val youtubeAuthAutoRefreshManager by lazy {
        YouTubeAuthAutoRefreshManager(
            httpClientProvider = { sharedOkHttpClient },
            context = application,
            authStore = youtubeAuthRepo,
            awaitWebViewRoute = { context -> WebViewNetworkRoute.awaitBackgroundAuthRoute(context) }
        )
    }

    internal suspend fun changeYouTubeAuth(updateAuth: () -> Unit) {
        withYouTubeAuthChange(
            updateAuth = updateAuth,
            stopRefresh = youtubeAuthAutoRefreshManager::resetForAccountChange,
            clearWebState = {
                moe.ouom.neriplayer.data.auth.web.clearWebViewLoginState(
                    application,
                    moe.ouom.neriplayer.data.auth.web.WebLoginPlatform.YOUTUBE
                )
            }
        )
    }

    private val youtubePlaybackBootstrapCoordinator = YouTubePlaybackBootstrapCoordinator()


    val playHistoryRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PlayHistoryRepository.getInstance(application)
    }
    val playbackStatsRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PlaybackStatsRepository.getInstance(application)
    }
    val trackInsightRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TrackInsightRepository.getInstance(application)
    }
    val trafficStatsRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        TrafficStatsRepository.getInstance(application)
    }
    val playlistUsageRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PlaylistUsageRepository.getInstance(application)
    }
    val localPlaylistPlaybackStatsRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LocalPlaylistPlaybackStatsRepository.getInstance(application)
    }
    val localPlaylistSortRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LocalPlaylistSortRepository(application)
    }
    val localLibrarySortRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LocalLibrarySortRepository(application)
    }
    /** 心动模式「不喜欢」名单（本地 DataStore，无官方接口可同步）。 */
    val localLibraryRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val playlistRepo = LocalPlaylistRepository.getInstance(application)
        moe.ouom.neriplayer.data.local.library.LocalLibraryRepository(
            context = application,
            playlists = playlistRepo.playlists,
            playlistsReady = playlistRepo.initializationReadyFlow,
            scope = scope,
            albumPlacements = moe.ouom.neriplayer.data.local.library.neteaseAlbumPlacementLookup(
                context = application,
                localOnly = settingsRepo.localOnlyModeFlow,
                client = { neteaseClient }
            )
        )
    }
    /** 本地库里认得出网易云来源的文件，界面把对应的歌曲当作已下载 */
    val neteaseLibraryCopies by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        NeteaseLibraryCopies.observe(application, LocalPlaylistRepository.getInstance(application).playlists, scope)
    }
    /** 「已下载的歌曲」里的全部内容 */
    val downloadedLibrarySongs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        observeDownloadedLibrarySongs(GlobalDownloadManager.downloadedSongs, neteaseLibraryCopies, scope)
    }
    val movedLocalSongsNotice by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { MovedLocalSongsNotice(application) }
    val dislikedSongRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DislikedSongRepository(application)
    }
    val biliFavoriteFolderCacheRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BiliCacheRepositories.createFavoriteFolder(application)
    }
    val biliArchiveCacheRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BiliCacheRepositories.createArchive(application)
    }
    val neteasePlaylistCacheRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        NeteasePlaylistCacheRepository(application)
    }
    val youtubeMusicPlaylistCacheRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        YouTubeMusicPlaylistCacheRepository(application)
    }


    private val modMedia = ModMedia(tunnelled = { isVpnActive(application) })
    val mods by lazy {
        val platforms = AppLxPlatforms({ searchManager }, { qqMusicSearchApi }, { kugouLyricsClient }) { query, offset, limit ->
            neteaseClient.searchSongsCancellable(query, limit, offset)
        }
        AppMods(application, scope, platforms, builtInPlatforms({ neteaseClient }, { biliClient }, { youtubeMusicClient }), modMedia)
    }

    // 共享 OkHttpClient: 受 DynamicProxySelector 管理
    val sharedOkHttpClient by lazy {
        val clientBuilder = OkHttpClient.Builder()
            .logHttpDiagnostics("shared")
            .dns(NetworkDns)
            .proxySelector(DynamicProxySelector)
            .addInterceptor(SubsonicResourceInterceptor { subsonicAccounts })
            .addInterceptor(modMedia)
            .addNetworkInterceptor(modMedia.connections)
            .addInterceptor { chain ->
                val request = chain.request()
                val host = request.url.host.lowercase()
                if (!isYouTubeHost(host)) {
                    return@addInterceptor chain.proceed(request)
                }
                if (!YouTubeFeatureGate.isEnabled()) {
                    throw YouTubeFeatureDisabledException()
                }
                if (ModMedia.isForMod(request) || !shouldApplyYouTubeRequestAuth(request.url)) {
                    return@addInterceptor chain.proceed(request)
                }

                val authSnapshot = youtubeAuthRepo.captureAuthSnapshot()
                val auth = authSnapshot.auth
                val originalHeaders = linkedMapOf<String, String>().apply {
                    request.headers.names().forEach { name ->
                        request.header(name)?.let { value -> put(name, value) }
                    }
                }
                val resolvedHeaders = when {
                    isYouTubeGoogleVideoHost(host) -> auth.buildYouTubeStreamRequestHeaders(
                        original = originalHeaders,
                        refererOrigin = request.header("Referer")
                            .orEmpty()
                            .removeSuffix("/")
                            .ifBlank {
                                request.header("Origin")
                                    .orEmpty()
                                    .removeSuffix("/")
                            }
                            .ifBlank { auth.origin.ifBlank { YOUTUBE_MUSIC_ORIGIN } },
                        streamUrl = request.url.toString()
                    )
                    isYouTubeInnertubeRequest(request) -> auth.buildYouTubeInnertubeRequestHeaders(
                        original = originalHeaders,
                        authorizationOrigin = auth.origin.ifBlank { YOUTUBE_MUSIC_ORIGIN },
                        includeAuthorization = true
                    )
                    else -> auth.buildYouTubePageRequestHeaders(
                        original = originalHeaders
                    )
                }
                val builder = request.newBuilder()
                request.headers.names().forEach { name ->
                    builder.removeHeader(name)
                }
                resolvedHeaders.forEach { (name, value) ->
                    builder.header(name, value)
                }
                val response = chain.proceed(builder.build())
                val setCookieHeaders = response.headers.values("Set-Cookie")
                if (setCookieHeaders.isNotEmpty()) {
                    runCatching {
                        youtubeAuthRepo.updateAuthIfCurrent(authSnapshot) { current ->
                            mergeYouTubeAuthCookieUpdates(
                                base = current,
                                setCookieHeaders = setCookieHeaders
                            )
                        }
                    }.onFailure { error ->
                        NPLogger.w("AppContainer", "Failed to merge YouTube Set-Cookie headers", error)
                    }
                }
                response
            }
            // 放在鉴权之后：请求头仍按原直链生成，只把分块请求改发到已知的跳转目标
            .addInterceptor(
                RedirectTargetReuseInterceptor(
                    shouldReuse = { url -> YouTubeGoogleVideoRangeSupport.shouldUseChunkedRange(url.toString()) }
                )
            )
        configureSharedOkHttpClient(clientBuilder).build()
    }

    // 网络客户端
    val neteaseClient by lazy {
        NeteaseClient(deviceName = { deviceDisplayName(applicationContext) }) {
            NeteaseYdDeviceTokenProvider(applicationContext)
                .getCommentToken()
        }.also { client ->
            neteaseCookieRepo.withCurrentCookies { cookies ->
                client.setPersistedCookies(cookies)
            }
        }
    }

    val neteasePodcastRepo by lazy { NeteasePodcastRepository(NeteaseClientPodcastRequests(neteaseClient)) }

    val podcastReadState by lazy { PodcastReadStateRepository.getInstance(application) }

    internal val neteaseFavoriteSync by lazy {
        moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteSync(
            settings = settingsRepo,
            client = { neteaseClient },
            accountCookies = {
                neteaseCookieRepo.getAccountsOnce().map { it.accountId to it.cookies }
            }
        ) {
            LocalPlaylistRepository.getInstance(application)
        }.also { scope.launch { it.readWhenHeartsNeedIt() } }
    }

    internal val serverFavoriteSync by lazy {
        ServerFavoriteSync(
            enabled = settingsRepo.settingFlow(AutoSettingsSchema.playback.serverFavoriteSyncEnabled),
            server = SubsonicServerFavorites { subsonicRepository },
            records = ServerFavoriteRecords.getInstance(application)
        ) { LocalPlaylistRepository.getInstance(application) }
    }

    internal val neteasePlaylistFavoriteSync by lazy {
        NeteasePlaylistFavoriteSync(
            scope = scope,
            local = FavoritePlaylistRepository.getInstance(application),
            enabled = settingsRepo.settingFlow(AutoSettingsSchema.playback.neteasePlaylistSyncEnabled)
        ) {
            val client = neteaseClient
            neteaseCookieRepo.withCurrentCookies { cookies ->
                client.setPersistedCookies(cookies)
                client.openFavoriteSession()
            }
        }
    }

    val localLibraryAutoRefresh by lazy {
        LocalLibraryAutoRefresh(application, scope, settingsRepo.localLibraryAutoRefreshEnabledFlow)
    }

    val playlistSourceSyncRepo by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PlaylistSourceSyncRepository(
            moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase.getInstance(application)
                .playlistSourceSyncDao()
        )
    }

    private val playlistSourceSyncManagerDelegate = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        PlaylistSourceSyncManager(
            context = application,
            scope = scope,
            syncRepo = playlistSourceSyncRepo,
            localPlaylistRepo = { LocalPlaylistRepository.getInstance(application) },
            neteaseFetcher = NeteasePlaylistSourceFetcher(
                client = neteaseClient,
                cookieRepo = neteaseCookieRepo,
                cacheRepo = neteasePlaylistCacheRepo
            ),
            biliFetcher = BiliFavoriteFolderSourceFetcher(
                client = biliClient,
                cookieRepo = biliCookieRepo
            ),
            isOffline = { !application.hasLikelyInternetAccess() }
        )
    }
    val playlistSourceSyncManager by playlistSourceSyncManagerDelegate
    val playlistSourceSyncManagerIfReady get() = playlistSourceSyncManagerDelegate.takeIf { it.isInitialized() }?.value

    val favoriteAutoDownload by lazy {
        FavoriteAutoDownload(
            context = application,
            scope = scope,
            enabled = settingsRepo.settingFlow(AutoSettingsSchema.download.autoDownloadFavoritesEnabled)
                .resubscribeOnFailure("autoDownloadFavorites"),
            repository = LocalPlaylistRepository.getInstance(application)
        )
    }

    val biliClient by lazy { BiliClient(biliCookieRepo, client = sharedOkHttpClient) }

    /** 歌曲百科仓库；数据源为网易云，其它来源返回 NotSupported。 */
    val songEncyclopediaRepository: SongEncyclopediaRepository by lazy {
        NeteaseSongEncyclopediaRepository(neteaseClient)
    }

    /** 心动模式官方推荐仓库；心动模式只用它，未登录时开不了。 */
    val heartbeatOfficialRepository: NeteasePlaymodeIntelligenceRepository by lazy {
        NeteasePlaymodeIntelligenceRepository(neteaseClient)
    }

    private val commentCache = CommentMemoryCache()
    private val neteaseComments = NeteaseCommentRepository(
        commentCache,
        episodeProgramId = { neteasePodcastRepo.programIdOf(it.resourceId, it.resourceTitle.orEmpty(), it.podcastName.orEmpty()) }
    ) { neteaseClient }
    private val biliComments = BiliCommentRepository(commentCache) { biliClient }
    private val modComments by lazy { ModCommentRepository(mods.sources.comments) }

    internal fun commentRepositoryFor(platform: CommentPlatform): CommentRepository = when (platform) {
        CommentPlatform.NETEASE -> neteaseComments
        CommentPlatform.BILIBILI -> biliComments
        CommentPlatform.MOD -> modComments
    }
    internal val biliSponsorBlockRepository by lazy { BiliSponsorBlockRepository(sharedOkHttpClient) }
    internal val biliVideoSkipRepository by lazy { BiliVideoSkipRepositoryProvider.getInstance(application) }
    private val youtubeMusicClientDelegate = lazy {
        YouTubeMusicClient(
            authRepo = youtubeAuthRepo,
            okHttpClient = sharedOkHttpClient,
            authAutoRefreshManager = youtubeAuthAutoRefreshManager
        )
    }
    val youtubeMusicClient: YouTubeMusicClient
        get() = youtubeMusicClientDelegate.value

    // 资料请求保留授权快照，不经过会更新账号 Cookie 的共享拦截器
    private val youtubeAccountProfileHttpClientDelegate = lazy {
        val clientBuilder = OkHttpClient.Builder()
            .logHttpDiagnostics("youtube-profile")
            .dns(NetworkDns)
            .proxySelector(DynamicProxySelector)
            .followRedirects(false)
            .addInterceptor { chain ->
                if (!YouTubeFeatureGate.isEnabled()) {
                    throw YouTubeFeatureDisabledException()
                }
                chain.proceed(chain.request())
            }
        configureSharedOkHttpClient(clientBuilder).build()
    }
    val youtubeAccountProfileClient by lazy {
        YouTubeAccountProfileClient(youtubeAccountProfileHttpClientDelegate.value)
    }

    // 功能 Repo 和 API
    val biliPlaybackRepository by lazy {
        val dataSource = BiliClientAudioDataSource(biliClient)
        BiliPlaybackRepository(dataSource) { settingsRepo.biliAudioQualityFlow.first() }
    }
    private val youtubeMusicPlaybackRepositoryDelegate = lazy {
        YouTubeMusicPlaybackRepository(
            okHttpClient = sharedOkHttpClient,
            audioQualityProvider = { settingsRepo.youtubeAudioQualityFlow.first() },
            playbackSourceProvider = { settingsRepo.youtubePlaybackSourceFlow.first() },
            authProvider = youtubeAuthRepo::getAuthOnce,
            authAutoRefreshManager = youtubeAuthAutoRefreshManager,
            applicationContext = application,
            bootstrapCoordinator = youtubePlaybackBootstrapCoordinator
        )
    }
    val youtubeMusicPlaybackRepository: YouTubeMusicPlaybackRepository
        get() = youtubeMusicPlaybackRepositoryDelegate.value
    private val youtubeMusicDownloadPlaybackRepositoryDelegate = lazy {
        YouTubeMusicPlaybackRepository(
            okHttpClient = sharedOkHttpClient.newBuilder()
                .logHttpDiagnostics("youtube-download")
                .callTimeout(YOUTUBE_DOWNLOAD_PLAYBACK_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build(),
            audioQualityProvider = { settingsRepo.youtubeAudioQualityFlow.first() },
            playbackSourceProvider = { settingsRepo.youtubePlaybackSourceFlow.first() },
            authProvider = youtubeAuthRepo::getAuthOnce,
            authAutoRefreshManager = youtubeAuthAutoRefreshManager,
            applicationContext = application,
            bootstrapCoordinator = youtubePlaybackBootstrapCoordinator
        )
    }
    val youtubeMusicDownloadPlaybackRepository: YouTubeMusicPlaybackRepository
        get() = youtubeMusicDownloadPlaybackRepositoryDelegate.value

    val cloudMusicSearchApi by lazy {
        CloudMusicSearchApi(neteaseClient, sharedOkHttpClient, debugLogging = BuildConfig.DEBUG)
    }
    val qqMusicSearchApi by lazy {
        QQMusicLyricsRepository(
            api = QQMusicSearchApi(sharedOkHttpClient, debugLogging = BuildConfig.DEBUG),
            amllTtmlClient = amllTtmlClient,
            amllLyricsEnabledProvider = { settingsRepo.amllLyricsEnabledFlow.first() }
        )
    }
    val searchManager by lazy {
        SearchManager { platform ->
            when (platform) {
                MusicPlatform.CLOUD_MUSIC -> cloudMusicSearchApi
                MusicPlatform.QQ_MUSIC -> qqMusicSearchApi
            }
        }
    }
    val lrcLibClient by lazy { LrcLibLyricsRepository(LrcLibClient(sharedOkHttpClient)) }
    val amllTtmlClient by lazy { AmllLyricsRepository(AmllTtmlClient(sharedOkHttpClient)) }
    val kugouLyricsClient by lazy { KugouLyricsRepository(KugouLyricsClient(sharedOkHttpClient)) }
    val editableLyricsMatcher by lazy {
        EditableLyricsMatcher(
            cloudMusicSearchApi = cloudMusicSearchApi,
            qqMusicSearchApi = qqMusicSearchApi,
            kugouLyricsClient = kugouLyricsClient,
            lrcLibClient = lrcLibClient,
            amllTtmlClient = amllTtmlClient,
            youtubeMusicClient = youtubeMusicClient
        )
    }
    internal val libraryLyrics by lazy {
        createLibraryLyrics(lyricsCacheDirectory(application), neteasePlaylistCacheRepo, qqMusicSearchApi, sharedOkHttpClient)
    }
    val lanListenTogether by lazy { moe.ouom.neriplayer.core.di.lan.AppLanModule.create() }
    val listenTogetherApi by lazy { ListenTogetherApi(sharedOkHttpClient) }
    private val listenTogetherOkHttpClient by lazy {
        sharedOkHttpClient.newBuilder()
            .logHttpDiagnostics("listen-together")
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }
    val listenTogetherWebSocketClient by lazy { ListenTogetherWebSocketClient(listenTogetherOkHttpClient) }
    val listenTogetherSessionManager by lazy {
        ListenTogetherSessionManager(
            api = listenTogetherApi,
            webSocketClient = listenTogetherWebSocketClient,
            playback = moe.ouom.neriplayer.core.player.ltw.PlayerManagerListenTogetherHost,
            platform = moe.ouom.neriplayer.core.di.ltw.AppListenTogetherPlatform,
            songMapper = moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
        )
    }

    /** 在线歌曲改过的歌名、歌手和封面 */
    val onlineSongInfo by lazy { OnlineSongInfoStore(File(application.filesDir, "online_song_info.jsonl"), scope) }

    fun launchBackgroundIo(block: suspend CoroutineScope.() -> Unit) = scope.launch(block = block)

    fun pauseYouTubeBackgroundWebWorkForForegroundLogin() {
        if (!::application.isInitialized) {
            return
        }
        if (youtubeMusicPlaybackRepositoryDelegate.isInitialized()) {
            youtubeMusicPlaybackRepositoryDelegate.value.clearAuthBoundCaches(
                cancelInFlightPlayableAudio = false
            )
        }
        if (youtubeMusicDownloadPlaybackRepositoryDelegate.isInitialized()) {
            youtubeMusicDownloadPlaybackRepositoryDelegate.value.clearAuthBoundCaches(
                cancelInFlightPlayableAudio = false
            )
        }
    }

    fun initialize(app: Application) {
        this.application = app
        primeProxySetting()
        YouTubeContentSettings.initialize(app)
        YouTubeCatalogSource.bind({ YouTubeContentSettings.preferences.value }, YouTubeContentSettings::systemLocale)
        initialized = true
        moe.ouom.neriplayer.core.integration.download.installDownloadDependencies()
        moe.ouom.neriplayer.core.di.player.installPlayerDependencies(app)
        moe.ouom.neriplayer.core.di.player.installHeartbeatDependencies()
        moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess.bind(
            downloads = moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads,
            covers = moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers,
            crashLogs = moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup(
                moe.ouom.neriplayer.core.crash.ExceptionHandler::clearCrashLogs
            )
        )
        moe.ouom.neriplayer.data.network.DataHttpClients.bind { sharedOkHttpClient }
        moe.ouom.neriplayer.data.sync.policy.SyncCoverUrlProjection.bind(
            prepare = { subsonicAccounts.load() },
            project = { subsonicAccounts.portableCoverUrl(it) }
        )
        moe.ouom.neriplayer.data.sync.host.SyncPlaybackActivity.bind {
            moe.ouom.neriplayer.core.player.PlayerManager.playbackControlPlayingFlow.value
        }
        moe.ouom.neriplayer.data.auth.youtube.YouTubeRotationHosts.bind(
            object : moe.ouom.neriplayer.data.auth.youtube.YouTubeRotationHost {
                override fun isInitialized() = AppContainer.isInitialized()
                override suspend fun isYouTubeEnabled() = settingsRepo.youtubeEnabledFlow.first()
                override val authStore get() = youtubeAuthRepo
            }
        )
        moe.ouom.neriplayer.data.local.database.maintenance.LegacyJsonCleanupRequests.bind(
            moe.ouom.neriplayer.core.startup.LegacyJsonCleanupScheduler::schedule
        )
        PlaylistSourceSyncWorkHosts.bind(object : PlaylistSourceSyncWorkHost {
            override suspend fun runPeriodicSync(isRetry: Boolean): Boolean = playlistSourceSyncManager.runPeriodicSync(isRetry)
        })
        mods.start()
        AudioDownloadManager.initialize(app)
        warmLocalPlaylistRepository()
        launchPlaylistSourceSync { keepPeriodicScheduleUpdated() }
        // 打开歌单和开始播放时直接就要用，先读进来
        onlineSongInfo
        warmBiliVideoSkipRepository()
        warmCoverUrlMapper()
        warmBiliCookieRepository()
        startCookieObserver()
        scope.launch { serverFavoriteSync.observe() }
        startBiliCookieObserver()
        startYouTubeAuthObserver()
        startSettingsObserver()
        warmYouTubePlaybackWhenNeeded()
    }

    private fun warmLocalPlaylistRepository() {
        scope.launch {
            runCatching {
                val repository = LocalPlaylistRepository.getInstance(application)
                if (!repository.awaitInitialized()) {
                    NPLogger.e("AppContainer", "Local playlist preload failed")
                }
            }.onFailure { error ->
                NPLogger.e("AppContainer", "Failed to preload local playlists", error)
            }
        }
    }

    /** 取管理器时会打开数据库，打不开只记日志，不能带着应用一起崩 */
    fun launchPlaylistSourceSync(block: suspend PlaylistSourceSyncManager.() -> Unit) {
        scope.launch {
            runCatching { playlistSourceSyncManager.block() }.onFailure { error ->
                NPLogger.e("AppContainer", "Playlist source sync task failed", error)
            }
        }
    }

    private fun warmBiliVideoSkipRepository() {
        scope.launch {
            runCatching {
                BiliVideoSkipRepositoryProvider.getInstance(application)
            }.onFailure { error ->
                NPLogger.e("AppContainer", "Failed to preload Bili video skip rules", error)
            }
        }
    }

    /** 播放引擎在主线程初始化时会用到它，先在 IO 上把加密存储打开 */
    private fun warmBiliCookieRepository() {
        scope.launch {
            runCatching { biliCookieRepo }
                .onFailure { error -> NPLogger.e("AppContainer", "Failed to preload Bili cookies", error) }
        }
    }

    private fun warmCoverUrlMapper() {
        scope.launch {
            runCatching {
                CoverUrlMapper.getInstance(application)
                subsonicAccounts.load()
            }.onFailure { error ->
                NPLogger.e("AppContainer", "Failed to preload cover URL mappings", error)
            }
        }
    }

    private fun primeProxySetting() {
        val initialBootstrapSettings = readBootstrapSettingsSnapshotSync(application)
        networkRoute = initialBootstrapSettings.networkRoute().also(NetworkRoute::install)
        YouTubeFeatureGate.update(initialBootstrapSettings.youtubeEnabled)
        ManagedDownloadStorage.primeSettings(
            directoryUri = initialBootstrapSettings.downloadDirectoryUri,
            directoryLabel = initialBootstrapSettings.downloadDirectoryLabel,
            fileNameTemplate = initialBootstrapSettings.downloadFileNameTemplate
        )
    }

    // 账号仓库首次构造要打开 Keystore 加密存储，可能还要读旧 DataStore；
    // 在 IO 协程里取 Flow，构造就不会落在 Application.onCreate 的主线程上
    private fun startCookieObserver() = scope.launch {
        neteaseCookieRepo.cookieFlow
            .onEach { cookies ->
                applyObservedNeteaseCookies(
                    cookies = cookies,
                    getClient = { neteaseClient },
                    getFavoriteSync = { neteaseFavoriteSync },
                    withCurrentCookiesIfMatches = neteaseCookieRepo::withCurrentCookiesIfMatches
                ) { client, favoriteSync, currentCookies ->
                    val favoriteSession = client.openFavoriteSession()
                    client.setPersistedCookies(currentCookies)
                    favoriteSync.invalidateAccount()
                    NPLogger.d("AppContainer", "NetEase cookies applied: loggedIn=${client.hasLogin()}, sameSession=${favoriteSession?.isCurrent == true}")
                    if (client.hasLogin() && favoriteSession?.isCurrent != true) {
                        scope.launch { favoriteSync.refresh() }
                        launchPlaylistSourceSync { onPlatformAuthChanged(PlaylistSyncSourceType.NETEASE_PLAYLIST) }
                    }
                }
            }
            .collect()
    }

    private fun startBiliCookieObserver() = scope.launch {
        biliLogins(biliCookieRepo.cookieFlow)
            .onEach { launchPlaylistSourceSync { onPlatformAuthChanged(PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER) } }
            .collect()
    }

    internal fun startYouTubeRotationScheduling() = scope.launch {
        combine(settingsRepo.youtubeEnabledFlow, youtubeAuthRepo.authFlow) { enabled, auth ->
            enabled && hasYouTubeRotationPrerequisites(auth.cookies)
        }.distinctUntilChanged()
            .onEach { eligible ->
                NPLogger.d("AppContainer", "YouTube auth rotation: scheduled=$eligible")
                if (eligible) YouTubeAuthRotationWorker.schedulePeriodicRotation(application)
                else YouTubeAuthRotationWorker.cancelPeriodicRotation(application)
            }
            .collect()
    }

    private fun startYouTubeAuthObserver() = scope.launch {
        youtubeAuthRepo.authFlow
            .drop(1)
            .distinctUntilChangedBy { bundle -> bundle.toWarmUpKey() }
            .onEach { bundle ->
                NPLogger.i("AppContainer", "YouTube auth changed: featureEnabled=${YouTubeFeatureGate.isEnabled()}, cookies=${bundle.cookies.size}")
                if (!YouTubeFeatureGate.isEnabled()) {
                    return@onEach
                }
                handleYouTubeAuthStateChanged(
                    bundle = bundle,
                    clearBootstrapCache = youtubeMusicClient::clearBootstrapCache,
                    clearPlaybackAuthBoundCaches = { cancelInFlight ->
                        youtubeMusicPlaybackRepository.clearAuthBoundCaches(cancelInFlight)
                        youtubeMusicDownloadPlaybackRepository.clearAuthBoundCaches(cancelInFlight)
                    },
                    evictConnections = sharedOkHttpClient.connectionPool::evictAll,
                    youtubeEnabled = YouTubeFeatureGate.isEnabled(),
                    warmBootstrapAsync = youtubeMusicPlaybackRepository::warmBootstrapAsync
                )
            }
            .collect()
    }

    /**
     * 将 DataStore 真值同步到启动快照，并更新依赖设置的运行时行为
     * 统一观察也覆盖配置导入等绕过设置页 setter 的写入入口
     */
    private fun startSettingsObserver() {
        application.dataStore.data
            .resubscribeOnFailure("settings")
            .onEach { preferences ->
                YouTubeContentSettings.publish(preferences.toYouTubeContentPreferences())
                persistStartupSettingsSnapshots(application, preferences)
            }
            .launchIn(scope)

        application.dataStore.data
            .resubscribeOnFailure("settings")
            .onEach { preferences ->
                applyNetworkRouteChange(
                    next = preferences.toBootstrapSettingsSnapshot().networkRoute(),
                    currentValue = networkRoute,
                    applyValue = { networkRoute = it.also(NetworkRoute::install) },
                    onChanged = {
                        WebViewNetworkRoute.refresh(scope, application)
                        sharedOkHttpClient.connectionPool.evictAll()
                        if (youtubeAccountProfileHttpClientDelegate.isInitialized()) {
                            youtubeAccountProfileHttpClientDelegate.value.connectionPool.evictAll()
                        }
                        neteaseClient.evictConnections()
                        AudioDownloadManager.notifyRecoveryOpportunity("proxy_changed")
                    }
                )
            }
            .launchIn(scope)

        settingsRepo.downloadDirectoryUriFlow
            .resubscribeOnFailure("downloadDirectoryUri")
            .onEach { uri ->
                ManagedDownloadStorage.updateCustomDirectoryUri(uri)
            }
            .launchIn(scope)

        settingsRepo.downloadDirectoryLabelFlow
            .resubscribeOnFailure("downloadDirectoryLabel")
            .onEach { label ->
                ManagedDownloadStorage.updateCustomDirectoryLabel(label)
            }
            .launchIn(scope)

        settingsRepo.downloadFileNameTemplateFlow
            .resubscribeOnFailure("downloadFileNameTemplate")
            .onEach { template ->
                ManagedDownloadStorage.updateDownloadFileNameTemplate(template)
            }
            .launchIn(scope)

        settingsRepo.youtubeEnabledFlow
            .resubscribeOnFailure("youtubeEnabled")
            .onEach { enabled ->
                val wasEnabled = YouTubeFeatureGate.isEnabled()
                YouTubeFeatureGate.update(enabled)
                if (wasEnabled && !enabled) {
                    if (youtubeMusicClientDelegate.isInitialized()) {
                        youtubeMusicClientDelegate.value.clearBootstrapCache()
                    }
                    if (youtubeMusicPlaybackRepositoryDelegate.isInitialized()) {
                        youtubeMusicPlaybackRepositoryDelegate.value.clearAuthBoundCaches()
                    }
                    if (youtubeMusicDownloadPlaybackRepositoryDelegate.isInitialized()) {
                        youtubeMusicDownloadPlaybackRepositoryDelegate.value.clearAuthBoundCaches()
                    }
                    AudioDownloadManager.cancelActiveYouTubeDownloads()
                    cancelYouTubeCalls()
                } else if (!wasEnabled && enabled) {
                    warmYouTubePlaybackOnAppStart()
                }
            }
            .launchIn(scope)
    }

    /** 内存小的设备留到真正播放时再做 */
    private fun warmYouTubePlaybackWhenNeeded() {
        if (application.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true) return
        val appVisible = AppVisibility(application).visible
        scope.launch {
            youTubeWarmUp.awaitNeeded(
                settingsRepo.disclaimerAcceptedFlow,
                settingsRepo.startupOnboardingCompletedFlow,
                appVisible,
                combine(settingsRepo.internationalizationEnabledFlow, youtubeAuthRepo.authFlow) { international, auth ->
                    international || auth.hasEffectiveAuth()
                }
            )
            warmYouTubePlaybackOnAppStart()
        }
    }

    internal fun warmYouTubePlaybackOnAppStart(
        backgroundWarmupAllowed: () -> Boolean = { !InstrumentationTestRuntime.isActive },
        loadWarmBootstrap: () -> (() -> Unit) = { ::warmYouTubePlaybackIfSettingAllows }
    ) {
        if (!YouTubeFeatureGate.isEnabled()) {
            return
        }
        warmYouTubePlaybackIfEnabled(
            youtubeEnabled = YouTubeFeatureGate.isEnabled(),
            backgroundWarmupAllowed = backgroundWarmupAllowed(),
            warmBootstrapAsync = { loadWarmBootstrap().invoke() }
        )
    }

    private fun warmYouTubePlaybackIfSettingAllows() {
        scope.launch {
            warmIfStillEnabled(settingsRepo.youtubeEnabledFlow.resubscribeOnFailure("youtubeWarmUp")) {
                youtubeMusicPlaybackRepository.warmBootstrapAsync()
            }
        }
    }

    private fun cancelYouTubeCalls() {
        val calls = sharedOkHttpClient.dispatcher.queuedCalls() +
            sharedOkHttpClient.dispatcher.runningCalls()
        calls.filter { call -> isYouTubeHost(call.request().url.host) }
            .forEach { call -> call.cancel() }
        if (youtubeAccountProfileHttpClientDelegate.isInitialized()) {
            youtubeAccountProfileHttpClientDelegate.value.dispatcher.cancelAll()
        }
    }

    private fun isYouTubeHost(host: String): Boolean {
        return isTrustedYouTubeHost(host)
    }

    private fun isYouTubeInnertubeRequest(request: Request): Boolean {
        val host = request.url.host.lowercase()
        val path = request.url.encodedPath.lowercase()
        return isYouTubeInnertubeHost(host) || path.startsWith("/youtubei/")
    }
}
