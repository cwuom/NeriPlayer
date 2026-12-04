package moe.ouom.neriplayer.core.player.download.wiring

import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.resource.permit.DownloadTransferPermitRegistry
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.core.player.download.playback.AudioDownloadPlaybackCoordinator
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPublisher
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadSongExecution
import moe.ouom.neriplayer.core.player.download.sidecar.AudioDownloadSidecars

internal class AudioDownloadCollaborators(
    val operationRegistry: AudioDownloadOperationRegistry,
    val cancellation: AudioDownloadCancellation,
    val networkRecovery: DownloadNetworkRecoveryMonitor,
    val completedAudioReferenceRegistry: AudioDownloadReferenceRegistry,
    val playbackCoordinator: () -> AudioDownloadPlaybackCoordinator,
    val references: AudioDownloadReferences,
    val sidecars: AudioDownloadSidecars,
    val progressStore: AudioDownloadProgressStore,
    val progressPublisher: AudioDownloadProgressPublisher,
    val transferPermitRegistry: DownloadTransferPermitRegistry,
    val songExecution: AudioDownloadSongExecution
)

internal fun buildAudioDownloadCollaborators(): AudioDownloadCollaborators = AudioDownloadCollaborators(
    operationRegistry = AudioDownloadManager.operationRegistry,
    cancellation = AudioDownloadManager.cancellation,
    networkRecovery = AudioDownloadManager.networkRecovery,
    completedAudioReferenceRegistry = AudioDownloadManager.completedAudioReferenceRegistry,
    // 保留播放协调器首次使用时才初始化的时机
    playbackCoordinator = { AudioDownloadManager.playbackCoordinator },
    references = AudioDownloadManager.references,
    sidecars = AudioDownloadManager.sidecars,
    progressStore = AudioDownloadManager.progressStore,
    progressPublisher = AudioDownloadManager.progressPublisher,
    transferPermitRegistry = AudioDownloadManager.transferPermitRegistry,
    songExecution = AudioDownloadManager.songExecution
)

internal class AudioDownloadHostCollaborators(
    val operationRegistry: () -> AudioDownloadOperationRegistry,
    val cancellation: () -> AudioDownloadCancellation,
    val networkRecovery: () -> DownloadNetworkRecoveryMonitor
)

internal fun buildAudioDownloadHostCollaborators(): AudioDownloadHostCollaborators =
    AudioDownloadHostCollaborators(
        // 宿主可能先于音频管理器初始化，等执行或取消时再取得共享状态
        operationRegistry = { AudioDownloadManager.operationRegistry },
        cancellation = { AudioDownloadManager.cancellation },
        networkRecovery = { AudioDownloadManager.networkRecovery }
    )

internal fun buildTransferPermitOwnersProvider(): () -> Set<String> =
    { AudioDownloadManager.transferPermitRegistry.snapshot().heldPermitOwners }
