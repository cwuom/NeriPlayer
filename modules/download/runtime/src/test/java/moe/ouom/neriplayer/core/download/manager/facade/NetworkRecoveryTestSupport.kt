package moe.ouom.neriplayer.core.download.manager.facade

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntimeTestSupport
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

internal fun Context.withValidatedNetwork(transport: Int): Context {
    val connectivity = mock(ConnectivityManager::class.java)
    val network = mock(Network::class.java)
    val capabilities = mock(NetworkCapabilities::class.java)
    `when`(connectivity.activeNetwork).thenReturn(network)
    `when`(connectivity.getNetworkCapabilities(network)).thenReturn(capabilities)
    `when`(capabilities.hasTransport(transport)).thenReturn(true)
    `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(true)
    `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(true)
    `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)).thenReturn(true)
    return object : ContextWrapper(this) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? =
            if (name == Context.CONNECTIVITY_SERVICE) connectivity else super.getSystemService(name)
    }
}

internal fun recoveryTriggersForTest(scope: CoroutineScope, onWake: () -> Unit): DownloadRecoveryTriggers {
    val manager = GlobalDownloadManager
    val runtime = DownloadRuntimeTestSupport()
    val dependencies = runtime.dependencies
    val wiring = runtime.wiring
    val network = mock(DownloadNetworkRecoveryMonitor::class.java)
    `when`(network.currentDownloadNetworkGeneration()).thenReturn(5L)
    return DownloadRecoveryTriggers(
        admission = manager.admission,
        batchPresentation = manager.batchPresentation,
        batchPresentations = manager.batchPresentations,
        downloadAdmissionGate = manager.downloadAdmissionGate,
        networkPolicy = DownloadNetworkPolicyState(),
        scheduling = mock(DownloadScheduling::class.java) {
            onWake()
            true
        },
        scope = scope,
        startupRecoveryState = DownloadStartupRecoveryState().apply { markStartupProgressRestoreReady() },
        taskStore = manager.taskStore,
        audioNetworkRecovery = network,
        downloadArtifactRecovery = wiring.downloadArtifactRecovery,
        downloadPendingRecovery = wiring.downloadPendingRecovery,
        downloadRecoveryCandidates = dependencies.downloadRecoveryCandidates,
        downloadInteractionPort = GlobalDownloadManagerInteractionPort,
        downloadNetworkPolicy = wiring.downloadNetworkPolicy
    )
}
