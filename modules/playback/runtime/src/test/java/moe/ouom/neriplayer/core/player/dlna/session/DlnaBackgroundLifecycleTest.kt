package moe.ouom.neriplayer.core.player.dlna.session

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import moe.ouom.neriplayer.core.player.audio.output.BackgroundAudioAnchor
import moe.ouom.neriplayer.core.player.service.usb.UsbExclusiveKeepAliveServiceHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DlnaBackgroundLifecycleTest {
    private val scope = TestScope(StandardTestDispatcher())
    private var foreground = true
    private var promoted = true
    private var revoked = false
    private var active = true
    private var raises = 0
    private var failed = 0
    private var presentations = 0
    private val renewals = mutableListOf<Boolean>()

    private val host = object : UsbExclusiveKeepAliveServiceHost {
        override fun foregroundStarted() = true
        override fun reassertForeground(reason: String): Boolean {
            if (revoked) throw IllegalStateException("service detached")
            raises++
            return promoted
        }
        override fun ensureForeground() = promoted
        override fun onForegroundFailure(reason: String) { failed++ }
        override fun updatePlaybackPresentation() { presentations++ }
    }

    @Test
    fun screenOffIsOnePromotionEvenWithRepeatedBroadcastsAndProgressEvents() = withController { controller, _ ->
        controller.onScreenInteractiveChanged(false)
        controller.onScreenInteractiveChanged(false)
        repeat(20) { controller.update("cast_progress") }
        assertEquals(listOf(true), renewals)
        assertEquals(1, raises)
        advance(2_000)
        assertEquals(2, raises)
        assertEquals(1, presentations)
    }

    @Test
    fun enteringTheBackgroundPreemptsTheSlowerForegroundCheck() = withController { controller, _ ->
        controller.update("initial")
        advance(60_000)
        assertEquals(6, renewals.size)
        assertEquals(0, raises)
        foreground = false
        controller.update("pause")
        assertEquals(1, raises)
        assertTrue(renewals.last())
        advance(2_000)
        assertEquals(2, raises)
        advance(58_000)
        assertEquals(31, raises)
        assertEquals(10, presentations)
    }

    @Test
    fun anInactiveTickResetsTheNextBackgroundTransition() = withController { controller, _ ->
        foreground = false
        controller.update("start")
        active = false
        advance(2_000)
        active = true
        controller.update("restart")
        assertEquals(2, raises)
        assertEquals(listOf(true, true), renewals)
    }

    @Test
    fun failedHeartbeatDropsTheAnchorBeforeHandingOff() = withController { controller, anchor ->
        foreground = false
        controller.update("start")
        promoted = false
        advance(6_000)
        assertEquals(1, failed)
        assertEquals("stop", mockingDetails(anchor).invocations.last().method.name)
        assertEquals(0, presentations)
    }

    @Test
    fun detachedForegroundHostCannotEscapeTheHeartbeat() = withController { controller, anchor ->
        foreground = false
        controller.update("start")
        revoked = true
        advance(2_000)
        assertEquals(1, failed)
        assertEquals("stop", mockingDetails(anchor).invocations.last().method.name)
    }

    @Test
    fun deniedServiceLookupCannotAbortCastInitialization() {
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.WIFI_SERVICE)).thenThrow(SecurityException())
        `when`(context.getSystemService(Context.POWER_SERVICE)).thenThrow(IllegalStateException())
        `when`(context.getSystemService(Context.CONNECTIVITY_SERVICE)).thenThrow(SecurityException())
        val locks = DlnaNetworkAndLockController(context, {}, {})
        locks.registerNetworkCallback()
        locks.acquireCastLocks()
        locks.releaseAll()
    }

    @Test
    fun delayedNetworkCallbacksCannotInvalidateTheNextRegistration() {
        val context = mock(Context::class.java)
        val manager = mock(ConnectivityManager::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(Context.CONNECTIVITY_SERVICE)).thenReturn(manager)
        val events = mutableListOf<String>()
        val locks = DlnaNetworkAndLockController(context, { events += "up" }, { events += "down" })
        fun register(): ConnectivityManager.NetworkCallback {
            locks.registerNetworkCallback()
            return mockingDetails(manager).invocations.last().getArgument(1)
        }
        val previous = register()
        locks.unregisterNetworkCallback()
        val current = register()
        val network = mock(Network::class.java)
        previous.onAvailable(network)
        current.onAvailable(network)
        previous.onLost(network)
        assertEquals(listOf("up"), events)
        current.onLost(network)
        current.onLost(network)
        assertEquals(listOf("up", "down"), events)
        locks.releaseAll()
    }

    private fun advance(millis: Long) {
        scope.advanceTimeBy(millis)
        scope.runCurrent()
    }

    private fun withController(block: (DlnaServiceKeepAliveController, BackgroundAudioAnchor) -> Unit) {
        mockConstruction(BackgroundAudioAnchor::class.java).use { anchors ->
            val controller = DlnaServiceKeepAliveController(
                context = RuntimeEnvironment.getApplication(),
                scope = scope,
                host = host,
                holdKeepAliveProvider = { active },
                appInForegroundProvider = { foreground },
                renewLocksAction = { renewals += it }
            )
            try {
                block(controller, anchors.constructed().single())
            } finally {
                controller.close()
            }
        }
    }
}
