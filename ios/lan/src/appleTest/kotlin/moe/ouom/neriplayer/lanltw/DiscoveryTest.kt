@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.lanltw

import android.content.Context
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.lan.LanDiscoveredRoom
import moe.ouom.neriplayer.lanltw.discovery.BonjourScope
import moe.ouom.neriplayer.lanltw.discovery.LanDiscovery
import moe.ouom.neriplayer.lanltw.discovery.readTextRecord
import moe.ouom.neriplayer.lanltw.discovery.textRecord
import moe.ouom.neriplayer.lanltw.session.lanHostAddress
import moe.ouom.neriplayer.lanltw.session.lanRank
import platform.CoreFoundation.CFRunLoopRunInMode
import platform.CoreFoundation.kCFRunLoopDefaultMode

class DiscoveryTest {
    @AfterTest
    fun restore() { BonjourScope.network = 0u }

    @Test
    fun textRecordsKeepNamesAndSkipBrokenParts() {
        val record = textRecord(linkedMapOf("room" to "abc", "name" to "小明的房间=1", "version" to "9"))
        assertContentEquals(byteArrayOf(8) + "room=abc".encodeToByteArray(), record.copyOf(9))
        assertEquals(mapOf("room" to "abc", "name" to "小明的房间=1", "version" to "9"), readTextRecord(record))
        // 键不分大小写，没有等号的和被截断的都不要
        assertEquals(mapOf("room" to "x"), readTextRecord(textRecord(mapOf("ROOM" to "x")) + byteArrayOf(4) + "flag".encodeToByteArray() + byteArrayOf(9, 1)))
        assertTrue(readTextRecord(ByteArray(0)).isEmpty())
    }

    @Test
    fun onlyAddressesOthersCanReachAreOffered() {
        assertEquals(listOf("en0", "en7", "bridge100"), listOf("bridge100", "utun3", "en7", "awdl0", "lo0", "pdp_ip0", "en0", "llw0").filter { lanRank(it) != null }.sortedBy { lanRank(it) })
        assertNull(lanRank("en"))
        val address = runBlocking { lanHostAddress(null) }
        assertTrue(address.isEmpty() || address.split('.').size == 4, address)
    }

    /** 只在本机上广播，不打扰同一个网络里的设备 */
    @Test
    fun roomsAreFoundAndDisappearAgain() {
        BonjourScope.network = BonjourScope.THIS_DEVICE
        val host = LanDiscovery(Context)
        val guest = LanDiscovery(Context)
        try {
            var problems = 0
            host.advertise(KEY, "客厅", 43210) { problems++ }
            guest.discover { problems++ }
            assertTrue(waitFor { guest.nearby.value.any { it.key == KEY } }, "没有找到房间")
            val room = guest.nearby.value.single { it.key == KEY }
            assertEquals(LanDiscoveredRoom(KEY, "客厅", room.address, 43210), room)
            assertEquals(4, room.address.split('.').size)
            host.unregister()
            assertTrue(waitFor { guest.nearby.value.none { it.key == KEY } }, "房间没有消失")
            assertEquals(0, problems)
        } finally {
            host.unregister()
            guest.stop()
        }
    }

    /** 回答都送到主队列上，要自己转起来 */
    private fun waitFor(done: () -> Boolean): Boolean {
        repeat(200) {
            if (done()) return true
            CFRunLoopRunInMode(kCFRunLoopDefaultMode, 0.05, false)
        }
        return done()
    }

    /** 这台电脑的模拟器里可能正开着别的房间，只看自己的 */
    private companion object { const val KEY = "0123456789ab-room" }
}
