package moe.ouom.neriplayer.core.download.manager.state

import androidx.annotation.VisibleForTesting
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import moe.ouom.neriplayer.core.download.MobileDataDownloadInterruptionRequest
import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType

/**
 * 下载网络策略：流量风险提示、移动网络中断确认、WIFI 绑定策略代次、移动网络放行与 WIFI 恢复探测
 * 跨多个字段的临界区由调用方持有 [wifiBoundPolicyMutationLock] / [interruptionRequestMutex] 完成
 */
internal class DownloadNetworkPolicyState {
    // 界面一个一个问，还没轮到的先放在这里
    private val trafficRiskRequests = MutableSharedFlow<TrafficRiskDownloadRequest>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    // 不用 asSharedFlow()：设备测试 MainActivityTrafficRiskDownloadTest 向这个真实事件流注入请求
    val trafficRiskDownloadRequests: SharedFlow<TrafficRiskDownloadRequest> =
        trafficRiskRequests
    private val trafficRiskRequestIds = AtomicLong(0L)

    private val interruptionRequest =
        MutableStateFlow<MobileDataDownloadInterruptionRequest?>(null)
    val mobileDataDownloadInterruptionRequest: StateFlow<MobileDataDownloadInterruptionRequest?> =
        interruptionRequest.asStateFlow()
    private val interruptionRequestIds = AtomicLong(0L)
    private val interruptionEpoch = AtomicLong(0L)
    val interruptionRequestMutex = Mutex()

    private val wifiBoundPolicyEpoch = AtomicLong(0L)
    val wifiBoundPolicyMutationLock = Any()

    @Volatile
    var mobileDataOverrideAllowed = false
        private set

    private val wifiRecoveryProbeLock = Any()
    private var wifiRecoveryProbeJob: Job? = null

    suspend fun emitTrafficRiskRequest(
        songs: List<SongItem>,
        networkType: TrafficNetworkType,
        isBatch: Boolean,
        onStarted: () -> Unit = {},
        quality: DownloadAudioQualitySelection? = null
    ) {
        trafficRiskRequests.emit(
            TrafficRiskDownloadRequest(
                id = trafficRiskRequestIds.incrementAndGet(),
                songs = songs,
                networkType = networkType,
                isBatch = isBatch,
                onStarted = onStarted,
                quality = quality
            )
        )
    }

    val currentInterruptionRequest: MobileDataDownloadInterruptionRequest?
        get() = interruptionRequest.value

    fun nextInterruptionRequestId(): Long = interruptionRequestIds.incrementAndGet()

    fun publishInterruptionRequest(request: MobileDataDownloadInterruptionRequest) {
        interruptionRequest.value = request
    }

    /** 只撤回仍是 [requestId] 的提示，保持原先先读后写的非原子语义 */
    fun withdrawInterruptionRequestIfCurrent(requestId: Long) {
        if (interruptionRequest.value?.id == requestId) {
            interruptionRequest.value = null
        }
    }

    /** 先推进代次再清空，让进行中的发布在复查代次时放弃 */
    fun dismissInterruptionRequest() {
        interruptionEpoch.incrementAndGet()
        interruptionRequest.value = null
    }

    fun interruptionEpoch(): Long = interruptionEpoch.get()

    fun wifiBoundPolicyEpoch(): Long = wifiBoundPolicyEpoch.get()

    fun advanceWifiBoundPolicyEpoch(): Long = wifiBoundPolicyEpoch.incrementAndGet()

    fun allowMobileDataOverride() {
        mobileDataOverrideAllowed = true
    }

    fun revokeMobileDataOverride() {
        mobileDataOverrideAllowed = false
    }

    /** 已有活跃探测时返回 false；[launchProbe] 在锁内执行，保证探测结束时的清理不会早于登记 */
    fun startWifiRecoveryProbeIfIdle(launchProbe: () -> Job): Boolean =
        synchronized(wifiRecoveryProbeLock) {
            if (wifiRecoveryProbeJob?.isActive == true) {
                return false
            }
            wifiRecoveryProbeJob = launchProbe()
            true
        }

    fun clearWifiRecoveryProbe() {
        synchronized(wifiRecoveryProbeLock) {
            wifiRecoveryProbeJob = null
        }
    }

    @VisibleForTesting
    fun overrideMobileDataAllowedForTest(allowed: Boolean) {
        mobileDataOverrideAllowed = allowed
    }
}
