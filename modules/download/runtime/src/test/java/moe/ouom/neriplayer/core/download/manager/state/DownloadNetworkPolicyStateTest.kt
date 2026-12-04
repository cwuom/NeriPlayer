package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.GlobalDownloadManager.MobileDataDownloadInterruptionRequest
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadNetworkPolicyStateTest {
    private val state = DownloadNetworkPolicyState()

    private fun request(id: Long) = MobileDataDownloadInterruptionRequest(
        id = id,
        networkType = TrafficNetworkType.MOBILE,
        taskCount = 1
    )

    @Test
    fun `traffic risk requests are exposed as the real mutable stream`() {
        // MainActivityTrafficRiskDownloadTest 向这个流注入请求；包装成只读流会让那条设备测试失败
        assertTrue(state.trafficRiskDownloadRequests is MutableSharedFlow<*>)
    }

    @Test
    fun `traffic risk requests carry increasing ids`() = runTest(UnconfinedTestDispatcher()) {
        val first = async { state.trafficRiskDownloadRequests.first() }
        state.emitTrafficRiskRequest(emptyList(), TrafficNetworkType.MOBILE, isBatch = true)
        val received = first.await()
        assertEquals(1L, received.id)
        assertTrue(received.isBatch)
        assertEquals(TrafficNetworkType.MOBILE, received.networkType)

        val second = async { state.trafficRiskDownloadRequests.first() }
        state.emitTrafficRiskRequest(emptyList(), TrafficNetworkType.MOBILE, isBatch = false)
        assertEquals(2L, second.await().id)
    }

    @Test
    fun `interruption request publish withdraw and dismiss`() {
        assertEquals(1L, state.nextInterruptionRequestId())
        assertEquals(2L, state.nextInterruptionRequestId())
        val published = request(5L)
        state.publishInterruptionRequest(published)
        assertSame(published, state.currentInterruptionRequest)
        assertSame(published, state.mobileDataDownloadInterruptionRequest.value)

        state.withdrawInterruptionRequestIfCurrent(6L)
        assertSame("a different id must not withdraw", published, state.currentInterruptionRequest)
        state.withdrawInterruptionRequestIfCurrent(5L)
        assertNull(state.currentInterruptionRequest)
        assertEquals("withdraw keeps the epoch", 0L, state.interruptionEpoch())

        state.publishInterruptionRequest(published)
        state.dismissInterruptionRequest()
        assertNull(state.currentInterruptionRequest)
        assertEquals(1L, state.interruptionEpoch())
    }

    @Test
    fun `wifi bound policy epoch and mobile data override`() {
        assertEquals(0L, state.wifiBoundPolicyEpoch())
        assertEquals(1L, state.advanceWifiBoundPolicyEpoch())
        assertEquals(1L, state.wifiBoundPolicyEpoch())

        assertFalse(state.mobileDataOverrideAllowed)
        state.allowMobileDataOverride()
        assertTrue(state.mobileDataOverrideAllowed)
        state.revokeMobileDataOverride()
        assertFalse(state.mobileDataOverrideAllowed)
        state.overrideMobileDataAllowedForTest(true)
        assertTrue(state.mobileDataOverrideAllowed)
    }

    @Test
    fun `wifi recovery probe starts only while idle`() {
        val active = Job()
        assertTrue(state.startWifiRecoveryProbeIfIdle { active })
        var launched = false
        assertFalse(state.startWifiRecoveryProbeIfIdle { launched = true; Job() })
        assertFalse("an active probe must not launch another", launched)

        state.clearWifiRecoveryProbe()
        assertTrue(state.startWifiRecoveryProbeIfIdle { Job() })

        val finished = Job().apply { complete() }
        state.clearWifiRecoveryProbe()
        assertTrue(state.startWifiRecoveryProbeIfIdle { finished })
        assertTrue("a finished probe does not block a new one", state.startWifiRecoveryProbeIfIdle { Job() })
        active.cancel()
    }
}
