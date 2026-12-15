package moe.ouom.neriplayer.core.player.download

import moe.ouom.neriplayer.data.model.download.execution.DownloadCoreCommitPhase

internal class DownloadCoreCommitTracker(
    var phase: DownloadCoreCommitPhase = DownloadCoreCommitPhase.STAGING
)
