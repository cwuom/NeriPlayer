package moe.ouom.neriplayer.core.download

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class ManagedDownloadSnapshotWarmup(private val scope: CoroutineScope) {
    private val lock = Any()
    private var job: Job? = null
    private var key: String? = null
    private var refreshSidecars = false

    fun schedule(cacheKey: String, refreshSidecars: Boolean, warmup: suspend () -> Unit) {
        synchronized(lock) {
            if (key == cacheKey && job?.isActive == true) {
                this.refreshSidecars = this.refreshSidecars || refreshSidecars
                return
            }
            key = cacheKey
            this.refreshSidecars = refreshSidecars
            job = scope.launch {
                warmup()
                synchronized(lock) {
                    if (key == cacheKey) {
                        job = null
                        this@ManagedDownloadSnapshotWarmup.refreshSidecars = false
                    }
                }
            }
        }
    }

    fun shouldRefreshSidecars(): Boolean = synchronized(lock) { refreshSidecars }
}

internal class ManagedDownloadSidecarRefreshThrottle {
    private val lock = Any()

    @Volatile
    private var lastKey: String? = null

    @Volatile
    private var lastRefreshAtMs = 0L

    inline fun <T> withLock(block: () -> T): T = synchronized(lock, block)

    fun wasRecentlyRefreshed(cacheKey: String, nowMs: Long): Boolean =
        lastKey == cacheKey && nowMs - lastRefreshAtMs < REFRESH_THROTTLE_MS

    fun recordRefresh(cacheKey: String) {
        lastKey = cacheKey
        lastRefreshAtMs = System.currentTimeMillis()
    }

    private companion object {
        const val REFRESH_THROTTLE_MS = 400L
    }
}

internal class ManagedDownloadStartupRecovery {
    @Volatile
    private var result = StartupRecoveryResult()

    private val notifications = MutableSharedFlow<StartupRecoveryResult>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val results: SharedFlow<StartupRecoveryResult> = notifications.asSharedFlow()

    fun record(result: StartupRecoveryResult) {
        this.result = result
    }

    fun publish(result: StartupRecoveryResult) {
        notifications.tryEmit(result)
    }

    fun consume(): StartupRecoveryResult {
        val captured = result
        result = StartupRecoveryResult()
        return captured
    }
}

internal class ManagedDownloadLyricsRefresh {
    // sidecar 目录刷新完成后通知播放页重新读取当前歌曲, 不让首帧等待 SAF
    private val mutableVersion = MutableStateFlow(0L)
    val version: StateFlow<Long> = mutableVersion.asStateFlow()

    fun notifyRefresh() {
        mutableVersion.value = mutableVersion.value + 1L
    }
}
