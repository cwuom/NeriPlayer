package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType

data class TrafficRiskDownloadRequest(
    val id: Long,
    val songs: List<SongItem>,
    val networkType: TrafficNetworkType,
    val isBatch: Boolean,
    /** 用户确认、批次真的建好以后调用 */
    val onStarted: () -> Unit = {},
    /** 下载前已经选好的音质，确认以后接着用它；null 就按设置来 */
    val quality: DownloadAudioQualitySelection? = null
) {
    val songCount: Int
        get() = songs.size
}

data class MobileDataDownloadBatchIdentity(
    val batchId: String,
    val generation: Long
)

internal data class WifiBoundNetworkPolicySnapshot(
    val policyBoundTasks: List<DownloadTask>,
    val displayWaitingTasks: List<DownloadTask>,
    val waitingSongs: List<SongItem>,
    val durableSongKeys: Set<String>,
    val policyBoundSongKeys: Set<String>,
    val affectedSongKeys: Set<String>,
    val batchIdentities: List<MobileDataDownloadBatchIdentity>,
    val wifiOnlySongKeys: Set<String> = emptySet()
) {
    /** 需要用户选择的数量；自动下载的歌曲只等 WIFI，不用问 */
    val taskCount: Int
        get() = (affectedSongKeys - wifiOnlySongKeys).size
}

data class MobileDataDownloadInterruptionRequest(
    val id: Long,
    val networkType: TrafficNetworkType,
    val taskCount: Int,
    /** 用户确认只对捕获时仍在等待的批次身份生效 */
    val batchIdentities: List<MobileDataDownloadBatchIdentity> = emptyList(),
    /** 保存提示出现时的网络代次，确认只作用于该提示捕获的批次 */
    val networkGeneration: Long = 0L
)

internal fun MobileDataDownloadBatchIdentity.toRoomBatchIdentity(): DownloadBatchIdentity {
    return DownloadBatchIdentity(
        batchId = batchId,
        generation = generation
    )
}
