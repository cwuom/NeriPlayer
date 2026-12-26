@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle.runtime

import android.app.Application
import androidx.annotation.VisibleForTesting
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.output.SystemAudioOffload
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.lifecycle.PlaybackMediaCacheOwner
import moe.ouom.neriplayer.core.player.lifecycle.fitsWithoutEviction
import moe.ouom.neriplayer.core.player.lifecycle.initializationIgnoreReason
import moe.ouom.neriplayer.core.player.lifecycle.migrateRetainedMediaCacheResources
import moe.ouom.neriplayer.core.player.lifecycle.prepareStoredMediaCacheIdentities
import moe.ouom.neriplayer.core.player.lifecycle.storedAudioDirectories
import moe.ouom.neriplayer.core.player.lifecycle.withStoredAudioCaches
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage

/**
 * 播放引擎句柄：Application、ExoPlayer、媒体缓存与 HTTP 数据源工厂
 * initialize/release 和缓存代码只能经这里的方法挂载、摘除和复位
 */
internal class PlayerEngineHandles(
    // 旧缓存导入跑在当次引擎的 IO scope 上，引擎重建会换 scope，所以按调用时读取
    private val mediaCacheMigrationScope: () -> CoroutineScope
) {
    @Volatile
    var initialized = false
        private set

    @Volatile
    var initializationInProgress = false
        private set
    private val initializationLock = Any()

    // 保持 lateinit 语义：未挂载时读取抛 UninitializedPropertyAccessException
    private var attachedApplication: Application? = null
    val application: Application
        get() = attachedApplication ?: throw UninitializedPropertyAccessException(
            "lateinit property application has not been initialized"
        )
    private var attachedPlayer: ExoPlayer? = null
    val player: ExoPlayer
        get() = attachedPlayer ?: throw UninitializedPropertyAccessException(
            "lateinit property player has not been initialized"
        )

    @Volatile
    var interactiveNowPlayingVisible: Boolean = false
        private set

    @Volatile
    var cache: Cache? = null
        private set
    @Volatile
    var playbackMediaCacheOwner: PlaybackMediaCacheOwner? = null
        private set
    @Volatile
    var mediaCacheMigrationJob: Job? = null
        private set
    var conditionalHttpFactory: ConditionalHttpDataSourceFactory? = null
        private set

    lateinit var stateFile: File
        private set
    lateinit var playbackStateFile: File
        private set

    // 当前缓存上限，与存储设置同步，不需要重建播放器
    @Volatile
    var currentCacheSize: Long = 1024L * 1024 * 1024
        private set

    val systemAudioOffload = SystemAudioOffload(requiresPcm = { lastRequiresPcmAudioProcessing != false })
    @Volatile
    var lastRequiresPcmAudioProcessing: Boolean? = null
        private set
    // 当前播放器上次下发的焦点处理方式，换播放器后失效
    private var appliedAudioFocusHandling: Boolean? = null
    // 启动卡死证明本机 offload sink 不可靠后, 进程内不再恢复 offload
    var audioOffloadStallFallbackActive = false
        private set
    // 系统解码器跟不上播放后，进程内一直用内置 FFmpeg
    @Volatile
    var decoderStarvationFallbackActive = false
        private set
    // 换过以后，能直接交给音频芯片的歌仍留给系统；又断音说明芯片其实没接手，之后一律用内置 FFmpeg
    @Volatile
    var offloadKeptAfterStarvation = true
        private set

    /**
     * 预热回调持有 owner 锁时发布缓存，释放方在主线程摘除；两边都经过这把锁，
     * 回调不会在摘除之后把已关闭的实例写回全局引用
     */
    private val mediaCachePublicationLock = Any()

    fun isApplicationInitialized(): Boolean = attachedApplication != null

    fun isPlayerInitialized(): Boolean = attachedPlayer != null

    fun isCacheInitialized(): Boolean = cache != null

    fun bindApplication(app: Application) {
        if (isApplicationInitialized()) return
        synchronized(initializationLock) {
            if (!isApplicationInitialized()) {
                attachedApplication = app
            }
        }
    }

    /** 已初始化或另一次初始化正在进行时返回 false，调用方应忽略本次 initialize */
    fun beginInitialization(): Boolean = synchronized(initializationLock) {
        val ignoreReason = initializationIgnoreReason(initialized, initializationInProgress)
        if (ignoreReason != null) {
            NPLogger.d("NERI-PlayerManager", ignoreReason)
            false
        } else {
            initializationInProgress = true
            true
        }
    }

    fun endInitializationAttempt() {
        synchronized(initializationLock) {
            initializationInProgress = false
        }
    }

    fun attachApplication(app: Application) {
        attachedApplication = app
    }

    fun markInitialized() {
        initialized = true
    }

    fun markUninitialized() {
        initialized = false
    }

    fun attachStateFiles(filesDir: File) {
        stateFile = File(filesDir, "last_playlist.json")
        playbackStateFile = File(filesDir, "last_playback_state.json")
    }

    fun attachPlayer(player: ExoPlayer) {
        attachedPlayer = player
        appliedAudioFocusHandling = null
    }

    fun releasePlayerAfterFailedInitialization() {
        if (isPlayerInitialized()) player.release()
    }

    fun stopAndReleasePlayer() {
        if (isPlayerInitialized()) {
            runCatching { player.stop() }
            player.release()
        }
    }

    fun attachConditionalHttpFactory(factory: ConditionalHttpDataSourceFactory) {
        conditionalHttpFactory = factory
    }

    fun closeConditionalHttpFactory() {
        conditionalHttpFactory?.close()
    }

    fun detachConditionalHttpFactory() {
        conditionalHttpFactory = null
    }

    fun updateInteractiveNowPlayingVisible(visible: Boolean) {
        interactiveNowPlayingVisible = visible
    }

    fun startWithCacheSize(bytes: Long) {
        currentCacheSize = bytes
    }

    fun updateCacheSizeLimit(bytes: Long) {
        currentCacheSize = bytes
        playbackMediaCacheOwner?.updateMaxCacheSize(currentCacheSize)
    }

    /** 返回 true 表示 PCM 处理需求有变化，调用方需要重新下发 offload 偏好 */
    fun recordPcmAudioProcessingRequirement(required: Boolean): Boolean {
        if (lastRequiresPcmAudioProcessing == required) return false
        lastRequiresPcmAudioProcessing = required
        return true
    }

    fun resetPcmAudioProcessingRequirement() {
        lastRequiresPcmAudioProcessing = null
    }

    /** 返回 true 表示当前播放器的焦点处理方式有变化，调用方需要重新下发音频属性 */
    fun recordAudioFocusHandling(handleFocus: Boolean): Boolean {
        if (appliedAudioFocusHandling == handleFocus) return false
        appliedAudioFocusHandling = handleFocus
        return true
    }

    fun activateAudioOffloadStallFallback() {
        audioOffloadStallFallbackActive = true
    }

    /** 返回 false 表示已经没有别的可换 */
    fun activateDecoderStarvationFallback(): Boolean {
        if (!decoderStarvationFallbackActive) {
            decoderStarvationFallbackActive = true
            return true
        }
        return offloadKeptAfterStarvation.also { offloadKeptAfterStarvation = false }
    }

    /**
     * 初始化线程只登记 owner；目录迁移、索引校验和 SimpleCache 打开在 [warmupScope] 预热，
     * 预热完成前播放数据源的 open 会在 loader 线程上等同一把锁
     */
    fun installPlaybackMediaCacheOwner(
        storage: PlaybackMediaCacheStorage,
        databaseProvider: DatabaseProvider,
        maxCacheSize: Long?,
        warmupScope: CoroutineScope
    ): PlaybackMediaCacheOwner {
        lateinit var owner: PlaybackMediaCacheOwner
        owner = PlaybackMediaCacheOwner(
            lazy {
                prepareStoredMediaCacheIdentities(storage)
                storage.prepare().activeDirectory
            },
            databaseProvider,
            maxCacheSize,
            recoveryDirectory = storage.recoveryDirectory,
            onCacheOpened = { opened ->
                synchronized(mediaCachePublicationLock) {
                    if (playbackMediaCacheOwner === owner) {
                        cache = opened
                        migrateRetainedPlaybackCaches(owner, storage)
                    }
                }
            },
            // 偏好快照缺失时缓存先以只读打开，旧缓存的导入要等真实上限到达后再做
            onCacheWritable = { opened ->
                synchronized(mediaCachePublicationLock) {
                    if (playbackMediaCacheOwner === owner && cache === opened) {
                        migrateRetainedPlaybackCaches(owner, storage)
                    }
                }
            }
        )
        playbackMediaCacheOwner = owner
        warmupScope.launch { owner.acquireCache() }
        return owner
    }

    /**
     * 依赖缓存内容的路径先等预热结束，避免把“尚未打开”误判成“没有缓存”；
     * 一律经过 owner 锁，发布缓存与登记旧库导入在回调里同时完成后才读
     */
    suspend fun awaitPlaybackMediaCache(): Cache? {
        val owner = playbackMediaCacheOwner ?: return cache
        return withContext(Dispatchers.IO) {
            owner.acquireCache()
            cache
        }
    }

    fun migrateRetainedPlaybackCaches(owner: PlaybackMediaCacheOwner, storage: PlaybackMediaCacheStorage) {
        val primary = cache ?: return
        if (!owner.canWriteCache) return
        val activeDirectory = owner.activeDirectory ?: return
        if (storedAudioDirectories(storage).none { it != activeDirectory && it.exists() }) return
        mediaCacheMigrationJob?.cancel()
        mediaCacheMigrationJob = mediaCacheMigrationScope().launch {
            withStoredAudioCaches(application, primary, activeDirectory) { legacy ->
                if (legacy !== primary) {
                    val result = migrateRetainedMediaCacheResources(primary, legacy, canImportResource = { length ->
                        fitsWithoutEviction(owner.maxCacheSize, primary.cacheSpace, length)
                    }) {
                        isActive && owner.canWriteCache && playbackMediaCacheOwner === owner && cache === primary
                    }
                    NPLogger.d("NERI-PlayerCache", "retained audio import: resources=${result.copiedResources}, bytes=${result.copiedBytes}, skipped=${result.skippedResources}, failed=${result.failedResources}")
                }
            }
        }
    }

    /** 按目录打开旧库前先停掉导入，避免两边同时持有同一个缓存目录 */
    suspend fun stopMediaCacheMigration() {
        mediaCacheMigrationJob?.cancelAndJoin()
        mediaCacheMigrationJob = null
    }

    fun releaseMediaCache() {
        // 先摘除再取消：摘除后回调无法再登记新的旧库导入
        val (owner, mediaCache) = detachPlaybackMediaCache()
        mediaCacheMigrationJob?.cancel()
        mediaCacheMigrationJob = null
        if (owner != null) owner.close() else mediaCache?.release()
    }

    private fun detachPlaybackMediaCache(): Pair<PlaybackMediaCacheOwner?, Cache?> =
        synchronized(mediaCachePublicationLock) {
            val detached = playbackMediaCacheOwner to cache
            playbackMediaCacheOwner = null
            cache = null
            detached
        }

    /** 测试用：lateinit 语义的句柄可能尚未挂载，用可空值保存现场 */
    @VisibleForTesting
    val applicationForTest: Application?
        get() = attachedApplication

    @VisibleForTesting
    val playerForTest: ExoPlayer?
        get() = attachedPlayer

    /** 测试用：替换全局句柄，未传的参数保持当前值；传 null 可把 application/player 复位为未挂载 */
    @VisibleForTesting
    fun installForTest(
        application: Application? = attachedApplication,
        player: ExoPlayer? = attachedPlayer,
        cache: Cache? = this.cache,
        playbackMediaCacheOwner: PlaybackMediaCacheOwner? = this.playbackMediaCacheOwner,
        mediaCacheMigrationJob: Job? = this.mediaCacheMigrationJob,
        conditionalHttpFactory: ConditionalHttpDataSourceFactory? = this.conditionalHttpFactory,
        currentCacheSize: Long = this.currentCacheSize,
        initialized: Boolean = this.initialized,
        initializationInProgress: Boolean = this.initializationInProgress,
        lastRequiresPcmAudioProcessing: Boolean? = this.lastRequiresPcmAudioProcessing,
        audioOffloadStallFallbackActive: Boolean = this.audioOffloadStallFallbackActive
    ) {
        attachedApplication = application
        if (attachedPlayer !== player) appliedAudioFocusHandling = null
        attachedPlayer = player
        this.cache = cache
        this.playbackMediaCacheOwner = playbackMediaCacheOwner
        this.mediaCacheMigrationJob = mediaCacheMigrationJob
        this.conditionalHttpFactory = conditionalHttpFactory
        this.currentCacheSize = currentCacheSize
        this.initialized = initialized
        this.initializationInProgress = initializationInProgress
        this.lastRequiresPcmAudioProcessing = lastRequiresPcmAudioProcessing
        this.audioOffloadStallFallbackActive = audioOffloadStallFallbackActive
    }
}
