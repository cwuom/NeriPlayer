package moe.ouom.neriplayer.core.player.service.usb

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDeviceAttachLauncherTest {

    @Test
    fun callerDoesNotWaitWhileTheSessionIsBusy() = runBlocking {
        val sessionFree = CountDownLatch(1)
        var admittedOn: Thread? = null
        var continuedOn: Thread? = null

        val job = CoroutineScope(coroutineContext).launchUsbDeviceAttach(
            admit = {
                admittedOn = Thread.currentThread()
                sessionFree.await(5, TimeUnit.SECONDS)
            },
            isStillAttached = { true },
            worker = Dispatchers.IO
        ) { continuedOn = Thread.currentThread() }

        // 会话仍被占用，调用方已经拿回控制权
        assertTrue(job.isActive)
        sessionFree.countDown()
        withTimeout(5_000) { job.join() }

        assertNotEquals(Thread.currentThread(), admittedOn)
        assertEquals(Thread.currentThread(), continuedOn)
    }

    @Test
    fun rejectedDeviceDoesNotResumePlayback() = runBlocking {
        var resumed = false
        var checkedPresence = false

        CoroutineScope(coroutineContext).launchUsbDeviceAttach(
            admit = { false },
            isStillAttached = { true.also { checkedPresence = true } }
        ) { resumed = true }.join()

        assertFalse(resumed)
        assertFalse(checkedPresence)
    }

    @Test
    fun deviceUnpluggedWhileWaitingDoesNotResumePlayback() = runBlocking {
        var resumed = false

        CoroutineScope(coroutineContext).launchUsbDeviceAttach(
            admit = { true },
            isStillAttached = { false }
        ) { resumed = true }.join()

        assertFalse(resumed)
    }
}
