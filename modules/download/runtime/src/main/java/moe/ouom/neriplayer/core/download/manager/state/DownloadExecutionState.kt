package moe.ouom.neriplayer.core.download.manager.state

import androidx.annotation.VisibleForTesting
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore

/**
 * 单曲执行期的共享状态：按歌曲分条带的执行锁、产物目录 lease、手动重试的传输提升请求、
 * metadata 后处理并发许可
 */
internal class DownloadExecutionState(
    songExecutionLockStripes: Int,
    metadataPostProcessingParallelism: Int,
    private val manualRetryBoostTtlNs: Long,
    private val nanoTime: () -> Long = System::nanoTime
) {
    private val songExecutionLocks = Array(songExecutionLockStripes) { Mutex() }
    private val artifactLeases = ConcurrentHashMap<String, String>()
    private val manualRetryTransferBoosts = ConcurrentHashMap<String, Long>()

    val metadataPostProcessingSemaphore = Semaphore(metadataPostProcessingParallelism)

    /** 用 songKey 的 SHA-256 前 4 字节选条带，同一首歌始终落在同一把锁上 */
    fun songExecutionMutex(songKey: String): Mutex {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(songKey.toByteArray(Charsets.UTF_8))
        val stripeValue = ((digest[0].toLong() and 0xffL) shl 24) or
            ((digest[1].toLong() and 0xffL) shl 16) or
            ((digest[2].toLong() and 0xffL) shl 8) or
            (digest[3].toLong() and 0xffL)
        val index = (stripeValue % songExecutionLocks.size).toInt()
        return songExecutionLocks[index]
    }

    fun bindArtifactLease(songKey: String, leaseId: String) {
        artifactLeases[songKey] = leaseId
    }

    /** 只释放仍属于 [leaseId] 的 lease，新请求换上的 lease 不受影响 */
    fun releaseArtifactLease(songKey: String, leaseId: String): Boolean =
        artifactLeases.remove(songKey, leaseId)

    /** [promote] 立即生效时撤回登记，避免之后的传输再次消费同一个提升 */
    fun requestManualRetryTransferBoost(operationId: String, promote: (String) -> Boolean) {
        val normalizedOperationId = operationId.trim().takeIf(String::isNotBlank) ?: return
        val requestedAtNs = nanoTime()
        manualRetryTransferBoosts[normalizedOperationId] = requestedAtNs
        if (promote(normalizedOperationId)) {
            manualRetryTransferBoosts.remove(normalizedOperationId, requestedAtNs)
        }
    }

    fun consumeManualRetryTransferBoost(operationId: String): Boolean {
        val normalizedOperationId = operationId.trim().takeIf(String::isNotBlank) ?: return false
        val requestedAtNs = manualRetryTransferBoosts.remove(normalizedOperationId) ?: return false
        val ageNs = (nanoTime() - requestedAtNs).coerceAtLeast(0L)
        return ageNs <= manualRetryBoostTtlNs
    }

    @VisibleForTesting
    fun dropArtifactLeaseForTest(songKey: String) {
        artifactLeases.remove(songKey)
    }
}
