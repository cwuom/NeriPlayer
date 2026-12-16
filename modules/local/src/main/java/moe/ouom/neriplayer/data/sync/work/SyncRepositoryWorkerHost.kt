package moe.ouom.neriplayer.data.sync.work

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.sync.SyncProvider
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncWorkerFailureKind
import moe.ouom.neriplayer.data.model.sync.SyncWorkerOutcome
import moe.ouom.neriplayer.data.sync.schedule.SyncWorkerFailureClassifier
import moe.ouom.neriplayer.data.sync.schedule.SyncWorkerFailurePolicy
import moe.ouom.neriplayer.data.sync.schedule.SyncWorkerHost
import moe.ouom.neriplayer.data.sync.runtime.SyncProtocolUpgradeRequiredException

internal class SyncRepositoryWorkerHost(
    private val provider: SyncProvider,
    private val readAutoSync: () -> Boolean,
    private val readConfigured: () -> Boolean,
    private val readProtocolUpgradeApproved: suspend () -> Boolean,
    private val readPlayback: () -> Boolean,
    private val readNetwork: () -> Boolean,
    private val defer: () -> Unit,
    private val sync: suspend () -> Result<SyncResult>,
    private val classifier: SyncWorkerFailureClassifier,
    private val readSilentFailure: suspend () -> Boolean,
    private val notifyFailure: (Throwable?) -> Unit
) : SyncWorkerHost {
    override fun autoSyncEnabled(): Boolean = readAutoSync().also { logBlocked(it, "auto sync is turned off") }
    override fun configured(): Boolean = readConfigured().also { logBlocked(it, "sync is not configured") }
    override suspend fun protocolUpgradeApproved(): Boolean =
        readProtocolUpgradeApproved().also { logBlocked(it, "the remote upgrade is waiting for confirmation") }
    override fun playbackActive(): Boolean = readPlayback()
    override fun validatedNetwork(): Boolean = readNetwork().also { logBlocked(it, "there is no validated network, will retry") }
    override fun deferForPlayback() {
        NPLogger.i(TAG, "$provider background sync deferred while music is playing")
        defer()
    }
    override suspend fun synchronize(): Result<SyncResult> = sync()

    override suspend fun handleFailure(error: Throwable?, manual: Boolean, unexpected: Boolean): SyncWorkerOutcome {
        if (error is SyncProtocolUpgradeRequiredException) return stoppedForUpgrade()
        val kind = classifier.classify(error)
        val silent = shouldReadSilentPreference(kind, manual) && readSilentFailure()
        return conclude(error, kind, manual, unexpected, silent)
    }

    private fun conclude(
        error: Throwable?,
        kind: SyncWorkerFailureKind,
        manual: Boolean,
        unexpected: Boolean,
        silent: Boolean
    ): SyncWorkerOutcome {
        val decision = SyncWorkerFailurePolicy.decide(provider, kind, manual, unexpected, silent)
        // 同步本身的失败已由管理器记录，任务外层抛出的异常只会出现在这里
        NPLogger.w(TAG, "$provider background sync failed: kind=$kind, manual=$manual, unexpected=$unexpected, " +
            "notify=${decision.notify}, outcome=${decision.outcome}", error.takeIf { unexpected })
        if (decision.notify) notifyFailure(error)
        return decision.outcome
    }

    private fun stoppedForUpgrade(): SyncWorkerOutcome {
        NPLogger.i(TAG, "$provider background sync stopped: the remote upgrade is waiting for confirmation")
        return SyncWorkerOutcome.SUCCESS
    }

    private fun logBlocked(allowed: Boolean, reason: String) {
        if (!allowed) NPLogger.i(TAG, "$provider background sync skipped: $reason")
    }

    private fun shouldReadSilentPreference(kind: SyncWorkerFailureKind, manual: Boolean): Boolean =
        provider == SyncProvider.GITHUB && kind == SyncWorkerFailureKind.OTHER && !manual

    private companion object {
        const val TAG = "SyncWorker"
    }
}
