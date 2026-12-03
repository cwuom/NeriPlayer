package moe.ouom.neriplayer.core.player.download.wiring

import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.sidecar.AudioDownloadSidecars

internal class AudioDownloadCollaborators(
    val operationRegistry: AudioDownloadOperationRegistry,
    val cancellation: AudioDownloadCancellation,
    val networkRecovery: DownloadNetworkRecoveryMonitor,
    val completedAudioReferenceRegistry: AudioDownloadReferenceRegistry,
    val playbackCoordinator: () -> AudioDownloadPlaybackCoordinator,
    val references: AudioDownloadReferences,
    val sidecars: AudioDownloadSidecars
)

internal fun buildAudioDownloadCollaborators(): AudioDownloadCollaborators = AudioDownloadCollaborators(
    operationRegistry = AudioDownloadManager.operationRegistry,
    cancellation = AudioDownloadManager.cancellation,
    networkRecovery = AudioDownloadManager.networkRecovery,
    completedAudioReferenceRegistry = AudioDownloadManager.completedAudioReferenceRegistry,
    // 保留播放协调器首次使用时才初始化的时机
    playbackCoordinator = { AudioDownloadManager.playbackCoordinator },
    references = AudioDownloadManager.references,
    sidecars = AudioDownloadManager.sidecars
)
