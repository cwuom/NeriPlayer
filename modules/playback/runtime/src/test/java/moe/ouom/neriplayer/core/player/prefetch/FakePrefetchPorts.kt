@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.media3.common.Player
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

/**
 * 默认没有播放缓存，媒体预取一律跳过；缓存校验记录调用和调用方变更守卫当时的取值，并返回预设结果。
 * [onPrepare] 在守卫求值前执行，用来模拟检查期间外部状态的变化
 */
internal class FakePrefetchCachePort : PrefetchCachePort {
    var readiness = CachePrefetchReadiness.READY_FOR_PREFETCH
    var synchronization = CachedPlaybackDescriptorSynchronizationResult.APPLIED
    val completeKeys = mutableSetOf<String>()
    val preparedKeys = mutableListOf<String>()
    val synchronizedKeys = mutableListOf<String>()
    val mutationGuards = mutableListOf<Boolean>()
    var onPrepare: () -> Unit = {}

    var cacheInstance: Cache? = null
    var cacheSize = 0L
    var cacheSizeFailure: RuntimeException? = null
    var writable = true
    var onWriteCheck: () -> Unit = {}
    var onCompleteCheck: (String) -> Unit = {}
    var upstream: ConditionalHttpDataSourceFactory? = null
    private val cacheSizeReadCount = AtomicInteger()
    val cacheSizeReads: Int get() = cacheSizeReadCount.get()

    override fun cache(): Cache? = cacheInstance

    override fun currentCacheSize(): Long {
        cacheSizeReadCount.incrementAndGet()
        cacheSizeFailure?.let { throw it }
        return cacheSize
    }

    override fun canWriteCache(): Boolean {
        onWriteCheck()
        return writable
    }
    override fun upstreamFactory(): ConditionalHttpDataSourceFactory? = upstream
    override fun hasCompleteCache(cacheKey: String): Boolean {
        onCompleteCheck(cacheKey)
        return cacheKey in completeKeys
    }

    override suspend fun prepareForPrefetch(
        cacheKey: String,
        shouldApplyMutation: () -> Boolean
    ): CachePrefetchReadiness {
        preparedKeys += cacheKey
        onPrepare()
        mutationGuards += shouldApplyMutation()
        return readiness
    }

    override suspend fun synchronizeDescriptor(
        cacheKey: String,
        audioInfo: PlaybackAudioInfo?,
        expectedContentLength: Long?,
        representationIdentity: String?,
        ownerSong: SongItem?,
        shouldApplyMutation: () -> Boolean
    ): CachedPlaybackDescriptorSynchronizationResult {
        synchronizedKeys += cacheKey
        mutationGuards += shouldApplyMutation()
        return synchronization
    }
}

/** [failureKind] 模拟解析器在失败时向重试预算上报的类别，[retryBudgets] 记录每次预取拿到的预算 */
internal class FakeGenericUrlPrefetchPort(private val scope: CoroutineScope) : GenericUrlPrefetchPort {
    var applicationInitialized = true
    var currentTrackReady = true
    var shuffleEnabled = false
    var repeat = Player.REPEAT_MODE_OFF
    var index = 0
    var playlist: List<SongItem> = emptyList()
    var localFallbackEnabled = false
    var readableLocalUris = emptySet<String>()
    var resolve: suspend (SongItem) -> SongUrlResult = { SongUrlResult.Failure }
    var localFallback: suspend (SongItem) -> SongUrlResult? = { null }
    var cacheKeyOf: (SongItem) -> String = { "key-${it.id}" }
    var failureKind: SongUrlFailureKind? = null
    val resolvedSongs = mutableListOf<SongItem>()
    val retryBudgets = mutableListOf<SongUrlRetryBudget>()

    override fun ioScope(): CoroutineScope = scope
    override fun isApplicationInitialized(): Boolean = applicationInitialized
    override fun isCurrentTrackReady(): Boolean = currentTrackReady
    override fun isShuffleEnabled(): Boolean = shuffleEnabled
    override fun repeatMode(): Int = repeat
    override fun currentIndex(): Int = index
    override fun currentPlaylist(): List<SongItem> = playlist
    override fun isLocalSong(song: SongItem): Boolean = song.mediaUri?.startsWith("content://") == true
    override fun isYouTubeTrack(song: SongItem): Boolean = extractYouTubeMusicVideoId(song.mediaUri) != null
    override fun isDirectStreamUrl(url: String?): Boolean = url?.startsWith("https://") == true
    override fun cacheKey(song: SongItem): String = cacheKeyOf(song)

    override suspend fun resolveForPrefetch(song: SongItem, retryBudget: SongUrlRetryBudget): SongUrlResult {
        resolvedSongs += song
        retryBudgets += retryBudget
        val result = resolve(song)
        failureKind?.let { retryBudget.recordFailure(it, retryNumber = 1) }
        return result
    }

    override fun currentTrackDurationMs(): Long = 180_000L
    override fun isNeteaseLocalFallbackEnabled(): Boolean = localFallbackEnabled
    override fun isReadableLocalMediaUri(url: String): Boolean = url in readableLocalUris
    override suspend fun resolveNeteaseMatchedLocalSource(song: SongItem): SongUrlResult? = localFallback(song)

    var refusalPremises = PrefetchRefusalContext(
        neteaseAccountKey = "account-a",
        alternateSourcesDeferred = false,
        localFallbackEnabled = false,
        autoBiliSourceEnabled = false
    )

    override fun refusalContext(): PrefetchRefusalContext = refusalPremises
}

/** 默认播放器尚未初始化，前置检查到此为止；需要走完检查的测试再提供播放器、队列和网络 */
internal class FakeServerMediaPrefetchPort : ServerMediaPrefetchPort {
    var repository: SubsonicRepository? = null
    @Volatile var playerInitialized = false
    @Volatile var exoPlayer: ExoPlayer? = null
    @Volatile var repeat = Player.REPEAT_MODE_OFF
    @Volatile var index = 0
    @Volatile var playlist: List<SongItem> = emptyList()
    @Volatile var appContext: Context? = null
    private val playerCheckCount = AtomicInteger()
    val playerChecks: Int get() = playerCheckCount.get()

    override fun subsonicRepository(): SubsonicRepository? = repository

    override fun isPlayerInitialized(): Boolean {
        playerCheckCount.incrementAndGet()
        return playerInitialized
    }

    override fun player(): ExoPlayer = exoPlayer ?: error("player is not available in unit tests")
    override fun repeatMode(): Int = repeat
    override fun currentIndex(): Int = index
    override fun currentPlaylist(): List<SongItem> = playlist
    override fun context(): Context = appContext ?: error("context is not available in unit tests")
}

/** 单账号服务端仓库；修订号和播放结果可在测试中途改动，修订号为 null 表示账号不可用 */
internal class FakeSubsonicAccount(ref: ServerSongRef) {
    @Volatile var revision: Long? = 1L
    @Volatile var playback: (SongItem) -> SongUrlResult = { SongUrlResult.Failure }
    private val playbackCount = AtomicInteger()
    val playbackRequests: Int get() = playbackCount.get()

    private val accounts: SubsonicAccounts = mock(SubsonicAccounts::class.java).also { accounts ->
        `when`(accounts.profile(ref.profileId)).thenAnswer {
            revision?.let { SubsonicProfile(ref.profileId, "Server", "https://music.test", "listener", revision = it) }
        }
    }

    // playback 是挂起函数，按方法名应答才能避开 Continuation 参数的匹配
    val repository: SubsonicRepository = mock(SubsonicRepository::class.java, Answer<Any?> { invocation ->
        when (invocation.method.name) {
            "getAccounts" -> accounts
            "playback" -> {
                playbackCount.incrementAndGet()
                playback(invocation.getArgument(0))
            }
            else -> RETURNS_DEFAULTS.answer(invocation)
        }
    })
}

/** 正在播放、已就绪且前向缓冲充足的播放器 */
internal fun readyServerPlayer(): ExoPlayer = mock(ExoPlayer::class.java).also { player ->
    `when`(player.isPlaying).thenReturn(true)
    `when`(player.playbackState).thenReturn(Player.STATE_READY)
    `when`(player.totalBufferedDuration).thenReturn(10_000L)
    `when`(player.duration).thenReturn(180_000L)
    `when`(player.currentPosition).thenReturn(30_000L)
}

/** 只提供连接状态和缓存目录的 Context；默认处在不计流量的活动网络上 */
internal class FakeNetworkContext(cacheDir: File = File("server-prefetch-cache")) {
    val connectivity: ConnectivityManager = mock(ConnectivityManager::class.java)
    val context: Context = mock(Context::class.java)

    init {
        `when`(context.getSystemService(Context.CONNECTIVITY_SERVICE)).thenReturn(connectivity)
        `when`(context.cacheDir).thenReturn(cacheDir)
        `when`(connectivity.activeNetwork).thenReturn(mock(Network::class.java))
        `when`(connectivity.isActiveNetworkMetered).thenReturn(false)
    }
}

internal class FakeYouTubePrefetchPort(private val scope: CoroutineScope) : YouTubePrefetchPort {
    var enabled = true
    var applicationInitialized = true
    var quality = "high"
    var otherPlayableQualities = emptyList<String>()
    var resolve: suspend (String) -> YouTubePlayableAudio? = { null }
    var youTubeTrack: (SongItem) -> Boolean = { extractYouTubeMusicVideoId(it.mediaUri) != null }
    val bootstrapWarmups = mutableListOf<Unit>()
    val kickedOff = mutableListOf<Pair<String, String>>()
    val cancelledResolves = mutableListOf<String?>()
    val resolvedVideoIds = mutableListOf<String>()

    override fun ioScope(): CoroutineScope = scope
    override fun isYouTubeEnabled(): Boolean = enabled
    override fun isApplicationInitialized(): Boolean = applicationInitialized
    override fun preferredQuality(): String = quality
    override fun isYouTubeTrack(song: SongItem): Boolean = youTubeTrack(song)
    override fun cacheKey(videoId: String, preferredQuality: String): String = "yt-$videoId-$preferredQuality"
    override fun playableCacheKeys(videoId: String, preferredQuality: String): List<String> =
        (listOf(preferredQuality) + otherPlayableQualities).map { cacheKey(videoId, it) }

    override fun warmBootstrap() {
        bootstrapWarmups += Unit
    }

    override fun kickoffPlayableAudioPrefetch(videoId: String, preferredQuality: String) {
        kickedOff += videoId to preferredQuality
    }

    override fun cancelPendingPrefetchResolves(exceptVideoId: String?) {
        cancelledResolves += exceptVideoId
    }

    override suspend fun resolvePlayableAudio(videoId: String, preferredQuality: String): YouTubePlayableAudio? {
        resolvedVideoIds += videoId
        return resolve(videoId)
    }
}
