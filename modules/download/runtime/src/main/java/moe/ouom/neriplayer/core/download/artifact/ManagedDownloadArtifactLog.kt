package moe.ouom.neriplayer.core.download.artifact

import moe.ouom.neriplayer.common.logging.NPLogger

internal const val MANAGED_DOWNLOAD_ARTIFACT_TAG = "ManagedDownloadArtifact"

/** 下载被当成已完成、进行中或需要修复时，用户看到的都是“点了没反应”，依据只在这里能看到 */
internal fun ManagedDownloadArtifactClaim.logClaim(source: String): ManagedDownloadArtifactClaim {
    val entity = when (val claim = this) {
        is ManagedDownloadArtifactClaim.Acquired -> claim.artifact
        is ManagedDownloadArtifactClaim.AlreadyDownloaded -> claim.artifact
        is ManagedDownloadArtifactClaim.InFlight -> claim.artifact
        is ManagedDownloadArtifactClaim.RepairRequired -> claim.artifact
    }
    NPLogger.d(
        MANAGED_DOWNLOAD_ARTIFACT_TAG,
        "下载准入判定: result=${javaClass.simpleName}, source=$source, stableKey=${entity.stableKey}, " +
            "root=${entity.rootKey}, state=${entity.state}, leaseId=${entity.leaseId}, " +
            "audio=${entity.audioName}, error=${entity.lastErrorCode}"
    )
    return this
}

internal fun logArtifactTransition(
    stableKey: String,
    from: ManagedDownloadArtifactState,
    to: ManagedDownloadArtifactState,
    leaseReleased: Boolean,
    errorCode: String?
) {
    NPLogger.d(
        MANAGED_DOWNLOAD_ARTIFACT_TAG,
        "下载成品状态变更: stableKey=$stableKey, $from -> $to, leaseReleased=$leaseReleased, error=$errorCode"
    )
}

internal fun logArtifactUpdateSkipped(
    stableKey: String,
    requested: ManagedDownloadArtifactState,
    reason: String
) {
    NPLogger.d(
        MANAGED_DOWNLOAD_ARTIFACT_TAG,
        "下载成品状态未变更: stableKey=$stableKey, requested=$requested, reason=$reason"
    )
}
