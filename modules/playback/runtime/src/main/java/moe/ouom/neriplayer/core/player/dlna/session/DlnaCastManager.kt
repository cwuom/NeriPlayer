package moe.ouom.neriplayer.core.player.dlna.session

import android.app.Application
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDeviceOptions
import java.util.concurrent.atomic.AtomicReference

/**
 * Integrated lossless DLNA casting controller for NeriPlayer (targeting Shanling EM7
 * and standard UPnP AVTransport/RenderingControl renderers).
 */
object DlnaCastManager {
    private val controller = AtomicReference(DlnaCastController())

    val castStateFlow: StateFlow<DlnaCastState> get() = controller.get().castStateFlow

    internal fun bindPlayerHost(host: PlayerSyncHost?) = controller.get().bindPlayerHost(host)

    fun ensureInitialized(application: Application) = controller.get().ensureInitialized(application)

    fun isCastingActive(): Boolean = controller.get().isCastingActive()

    fun isRemotePlaying(): Boolean = controller.get().isRemotePlaying()

    fun isRemoteBuffering(): Boolean = controller.get().isRemoteBuffering()

    fun shouldHoldBackgroundKeepAlive(): Boolean = controller.get().shouldHoldBackgroundKeepAlive()

    fun renewCastLocks(forceRenew: Boolean = false) = controller.get().renewCastLocks(forceRenew)

    fun nudgePolling() = controller.get().nudgePolling()

    fun refreshDiscovery() = controller.get().refreshDiscovery()

    fun addManualDevice(addressOrUrl: String, onComplete: (Result<DlnaDevice>) -> Unit = {}) =
        controller.get().addManualDevice(addressOrUrl, onComplete)

    fun removeManualDevice(udn: String) = controller.get().removeManualDevice(udn)

    fun updateDeviceOptions(udn: String, transform: (DlnaDeviceOptions) -> DlnaDeviceOptions) =
        controller.get().updateDeviceOptions(udn, transform)

    fun selectDevice(device: DlnaDevice) = controller.get().selectDevice(device)

    fun switchToLocalPlayback(resumeLocalPlayback: Boolean = true, forceLocalPaused: Boolean = false) =
        controller.get().switchToLocalPlayback(resumeLocalPlayback, forceLocalPaused)

    fun disableStrictLosslessAndRetryCurrent(
        expectedDeviceUdn: String? = null,
        expectedSongKey: String? = null
    ) = controller.get().disableStrictLosslessAndRetryCurrent(expectedDeviceUdn, expectedSongKey)

    fun castSong(song: SongItem, startPositionMs: Long = 0L, autoPlay: Boolean = true, admit: suspend () -> Boolean = { true }) =
        controller.get().castSong(song, startPositionMs, autoPlay, admit)

    fun invalidateQueuedNext() = controller.get().invalidateQueuedNext()

    fun onQueueFinishedStop() = controller.get().onQueueFinishedStop()

    fun playRemote() = controller.get().playRemote()

    fun pauseRemote() = controller.get().pauseRemote()

    fun seekRemote(positionMs: Long) = controller.get().seekRemote(positionMs)

    fun setRemoteVolume(volume: Int) = controller.get().setRemoteVolume(volume)

    fun release() = controller.get().release()

    @VisibleForTesting
    internal fun replaceForTest(controller: DlnaCastController): DlnaCastController =
        this.controller.getAndSet(controller)
}
