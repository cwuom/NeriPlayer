package moe.ouom.neriplayer.core.player.debug

import android.app.Application
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PlayerMainThreadContractTest {
    private val violations = mutableListOf<IllegalStateException>()
    private var previousEnabled = false
    private lateinit var previousIsMainThread: () -> Boolean
    private lateinit var previousOnViolation: (IllegalStateException) -> Unit

    @Before
    fun captureContract() {
        previousEnabled = PlayerMainThreadContract.enabled
        previousIsMainThread = PlayerMainThreadContract.isMainThread
        previousOnViolation = PlayerMainThreadContract.onViolation
        PlayerMainThreadContract.onViolation = { violations += it }
    }

    @After
    fun restoreContract() {
        PlayerMainThreadContract.enabled = previousEnabled
        PlayerMainThreadContract.isMainThread = previousIsMainThread
        PlayerMainThreadContract.onViolation = previousOnViolation
    }

    @Test
    fun `release builds never report background calls`() {
        PlayerMainThreadContract.enabled = false
        PlayerMainThreadContract.isMainThread = { false }

        PlayerMainThreadContract.check("play")

        assertTrue(violations.isEmpty())
    }

    @Test
    fun `debuggable builds report a background call with the entry and its stack`() {
        PlayerMainThreadContract.enabled = true
        PlayerMainThreadContract.isMainThread = { false }

        PlayerMainThreadContract.check("play")

        val violation = violations.single()
        assertTrue(violation.message!!.contains("PlayerManager.play"))
        assertTrue(violation.stackTrace.isNotEmpty())
    }

    @Test
    fun `main thread calls pass in debuggable builds`() {
        PlayerMainThreadContract.enabled = true
        PlayerMainThreadContract.isMainThread = previousIsMainThread

        PlayerMainThreadContract.check("play")

        assertTrue(violations.isEmpty())
    }

    @Test
    fun `tests can turn a violation into a failure`() {
        PlayerMainThreadContract.enabled = true
        PlayerMainThreadContract.isMainThread = { false }
        PlayerMainThreadContract.onViolation = { throw it }

        assertThrows(IllegalStateException::class.java) { PlayerMainThreadContract.check("seekTo") }
    }

    @Test
    fun `the contract follows the debuggable flag of the application`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val previousFlags = app.applicationInfo.flags
        try {
            app.applicationInfo.flags = previousFlags or ApplicationInfo.FLAG_DEBUGGABLE
            PlayerMainThreadContract.enableFor(app)
            assertTrue(PlayerMainThreadContract.enabled)

            app.applicationInfo.flags = previousFlags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
            PlayerMainThreadContract.enableFor(app)
            assertFalse(PlayerMainThreadContract.enabled)
        } finally {
            app.applicationInfo.flags = previousFlags
        }
        assertEquals(0, violations.size)
    }
}
