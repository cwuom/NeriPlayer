package moe.ouom.neriplayer.lanltw.discovery

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.ext.SdkExtensions
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import moe.ouom.neriplayer.data.model.lan.LAN_PROTOCOL_VERSION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LanDiscoveryTest {
    private val scans = mutableListOf<NsdManager.DiscoveryListener>()
    private val lookups = mutableListOf<Pair<String, NsdManager.ResolveListener>>()
    private var errors = 0
    private val manager = mock(NsdManager::class.java).also { nsd ->
        doAnswer { scans.add(it.getArgument(2)); null }.`when`(nsd)
            .discoverServices(anyString(), anyInt(), any(NsdManager.DiscoveryListener::class.java))
        doAnswer { lookups.add(it.getArgument<NsdServiceInfo>(0).serviceName to it.getArgument(1)); null }.`when`(nsd)
            .resolveService(any(NsdServiceInfo::class.java), any(NsdManager.ResolveListener::class.java))
    }
    private val discovery = LanDiscovery(object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? =
            if (name == NSD_SERVICE) manager else super.getSystemService(name)
    })

    private fun scan() = discovery.discover { errors++ }
    private fun refresh() { discovery.stop(); scan() }
    private fun names() = discovery.nearby.value.map { it.name }
    private fun service(name: String) = NsdServiceInfo().apply { serviceName = name }
    private fun room(name: String) = service(name).apply {
        host = InetAddress.getByName("192.168.1.2")
        port = 39001
        setAttribute("room", "id-$name")
        setAttribute("name", name)
        setAttribute("version", LAN_PROTOCOL_VERSION.toString())
    }

    @Test fun roomsAreLookedUpOneAtATimeAndLeaveTheListWhenLost() {
        scan()
        scans[0].onServiceFound(service("a"))
        scans[0].onServiceFound(service("b"))
        assertEquals(listOf("a"), lookups.map { it.first })
        lookups[0].second.onServiceResolved(room("a"))
        lookups[1].second.onServiceResolved(room("b"))
        assertEquals(listOf("a", "b"), names())
        scans[0].onServiceLost(service("a"))
        assertEquals(listOf("b"), names())
    }

    @Test fun aRoomThatGoesAwayNoLongerHoldsUpTheOthers() {
        scan()
        listOf("gone", "waiting", "a").forEach { scans[0].onServiceFound(service(it)) }
        scans[0].onServiceLost(service("waiting"))
        scans[0].onServiceLost(service("gone"))
        verify(manager).stopServiceResolution(lookups[0].second)
        assertEquals(listOf("gone", "a"), lookups.map { it.first })
        lookups[1].second.onServiceResolved(room("a"))
        assertEquals(listOf("a"), names())
    }

    @Test fun refreshGivesUpALookupThatNeverAnswers() {
        scan()
        scans[0].onServiceFound(service("gone"))
        refresh()
        verify(manager).stopServiceResolution(lookups[0].second)
        scans[1].onServiceFound(service("a"))
        scans[1].onServiceFound(service("b"))
        assertEquals(listOf("gone", "a"), lookups.map { it.first })
        // 被撤回的解析仍可能迟到，它不能把旧房间放进列表，也不能替新的解析让出位置
        lookups[0].second.onServiceResolved(room("gone"))
        assertEquals(listOf("gone", "a"), lookups.map { it.first })
        lookups[1].second.onServiceResolved(room("a"))
        lookups[2].second.onServiceResolved(room("b"))
        assertEquals(listOf("a", "b"), names())
    }

    @Config(sdk = [33])
    @Test fun android13GivesUpALookupOnlyWithTheSystemUpdateThatAllowsIt() {
        assertEquals(listOf("gone"), lookupsAfterRefreshOnAndroid13(extension = 6))
        assertEquals(listOf("gone", "a"), lookupsAfterRefreshOnAndroid13(extension = 7))
    }

    /** 测试用的 Android 13 镜像早于那次系统更新，没有撤回方法可供核对，所以只看解析的位置有没有让出来 */
    private fun lookupsAfterRefreshOnAndroid13(extension: Int): List<String> =
        mockStatic(SdkExtensions::class.java).use { extensions ->
            extensions.`when`<Int> { SdkExtensions.getExtensionVersion(33) }.thenReturn(extension)
            val fresh = LanDiscoveryTest()
            fresh.scan()
            fresh.scans[0].onServiceFound(service("gone"))
            fresh.refresh()
            fresh.scans[1].onServiceFound(service("a"))
            fresh.lookups.map { it.first }
        }

    @Config(sdk = [32])
    @Test fun olderSystemsFinishTheLookupInProgressBeforeStartingAnother() {
        scan()
        scans[0].onServiceFound(service("slow"))
        refresh()
        scans[1].onServiceFound(service("a"))
        assertEquals(listOf("slow"), lookups.map { it.first })
        lookups[0].second.onResolveFailed(service("slow"), NsdManager.FAILURE_INTERNAL_ERROR)
        lookups[1].second.onServiceResolved(room("a"))
        assertEquals(listOf("a"), names())
    }

    @Config(sdk = [32])
    @Test fun aRoomInTheListSurvivesARefreshWhileAnotherLookupIsStuck() {
        scan()
        listOf("a", "b", "gone").forEach { scans[0].onServiceFound(service(it)) }
        lookups[0].second.onServiceResolved(room("a"))
        lookups[1].second.onServiceResolved(room("b"))
        assertEquals(listOf("a", "b", "gone"), lookups.map { it.first })

        refresh()
        assertEquals(emptyList<String>(), names())
        scans[1].onServiceFound(service("a"))
        assertEquals("b was not found again", listOf("a"), names())

        // 卡住的解析终于有了结果，再按新的地址更新
        lookups[2].second.onResolveFailed(service("gone"), NsdManager.FAILURE_INTERNAL_ERROR)
        lookups[3].second.onServiceResolved(room("a").apply { port = 39002 })
        assertEquals(listOf("a" to 39002), discovery.nearby.value.map { it.name to it.port })
    }

    @Config(sdk = [32, 35])
    @Test fun theOnlyRoomStaysInTheListWhenItsOwnLookupIsStuckAfterARefresh() {
        scan()
        scans[0].onServiceFound(service("a"))
        lookups[0].second.onServiceResolved(room("a"))
        refresh()
        scans[1].onServiceFound(service("a"))
        assertEquals(listOf("a", "a"), lookups.map { it.first })
        assertEquals("the lookup has not answered yet", listOf("a"), names())
        lookups[1].second.onServiceResolved(room("a").apply { port = 39002 })
        assertEquals(listOf("a" to 39002), discovery.nearby.value.map { it.name to it.port })
    }

    @Config(sdk = [32, 35])
    @Test fun aRoomThatCannotBeLookedUpAgainLeavesTheListInsteadOfKeepingAnOldAddress() {
        scan()
        listOf("a", "b").forEach { scans[0].onServiceFound(service(it)) }
        lookups[0].second.onServiceResolved(room("a"))
        lookups[1].second.onServiceResolved(room("b"))
        refresh()
        listOf("a", "b").forEach { scans[1].onServiceFound(service(it)) }
        assertEquals(listOf("a", "b"), names())
        lookups[2].second.onResolveFailed(service("a"), NsdManager.FAILURE_INTERNAL_ERROR)
        assertEquals(listOf("b"), names())
        lookups[3].second.onServiceResolved(room("b"))
        // 手机有两张网卡时同一个房间会报两次，第二次没查到不能把查到的赶走
        scans[1].onServiceFound(service("b"))
        lookups[4].second.onResolveFailed(service("b"), NsdManager.FAILURE_INTERNAL_ERROR)
        assertEquals(listOf("b"), names())
    }

    @Config(sdk = [32])
    @Test fun aRoomThatWasLostIsNotShownFromMemory() {
        scan()
        listOf("a", "gone").forEach { scans[0].onServiceFound(service(it)) }
        lookups[0].second.onServiceResolved(room("a"))
        scans[0].onServiceLost(service("a"))
        refresh()
        scans[1].onServiceFound(service("a"))
        assertEquals(emptyList<String>(), names())
    }

    @Test fun aFailureReportedWhileRefreshingLeavesTheNewScanRunning() {
        scan()
        val refreshing = AtomicReference<Thread>()
        var errorsWhenTheNewScanStarted = -1
        doAnswer {
            // 失败回调正在收尾时用户点了刷新：没有锁的话，刷新会在这里整个跑完
            if (refreshing.get() == null) {
                refreshing.set(thread { discovery.stop(); errorsWhenTheNewScanStarted = errors; scan() })
                refreshing.get().join(300)
            }
            null
        }.`when`(manager).stopServiceDiscovery(any(NsdManager.DiscoveryListener::class.java))
        scans[0].onStartDiscoveryFailed("_neriplayer._tcp.", NsdManager.FAILURE_INTERNAL_ERROR)
        refreshing.get().join(5_000)
        assertEquals(2, scans.size)
        // 旧错误必须在 stop() 返回之前报完，刷新才能把它清掉
        assertEquals(1, errorsWhenTheNewScanStarted)
        assertEquals(1, errors)
        scans[1].onServiceFound(service("a"))
        lookups[0].second.onServiceResolved(room("a"))
        assertEquals(listOf("a"), names())
        verify(manager, never()).stopServiceDiscovery(scans[1])
        discovery.stop()
        verify(manager).stopServiceDiscovery(scans[1])
    }

    @Test fun failuresOfAReplacedScanAreIgnored() {
        scan()
        refresh()
        scans[0].onStartDiscoveryFailed("_neriplayer._tcp.", NsdManager.FAILURE_INTERNAL_ERROR)
        assertEquals(0, errors)
        scans[1].onStartDiscoveryFailed("_neriplayer._tcp.", NsdManager.FAILURE_INTERNAL_ERROR)
        assertEquals(1, errors)
        scan()
        assertEquals(3, scans.size)
    }

    @Test fun aScanRefusedOutrightIsReportedAndCanBeRetried() {
        doThrow(IllegalStateException("nsd off")).doAnswer { scans.add(it.getArgument(2)); null }.`when`(manager)
            .discoverServices(anyString(), anyInt(), any(NsdManager.DiscoveryListener::class.java))
        scan()
        assertEquals(1, errors)
        assertTrue(scans.isEmpty())
        scan()
        assertEquals(1, scans.size)
    }
}
