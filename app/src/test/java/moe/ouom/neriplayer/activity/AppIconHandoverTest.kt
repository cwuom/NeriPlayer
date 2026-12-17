package moe.ouom.neriplayer.activity

import android.content.Intent
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppIconHandoverTest {
    @Test
    fun `only the reopened main screen receives the saved state once`() {
        val state = Bundle()
        val reopened = Intent()
        AppIconHandover.offer(reopened, state)

        assertNull(AppIconHandover.take(Intent(Intent.ACTION_VIEW)))
        assertNull(AppIconHandover.take(null))
        assertSame(state, AppIconHandover.take(reopened))
        assertNull(AppIconHandover.take(reopened))
    }

    @Test
    fun `two windows reopening together keep their own state`() {
        val first = Bundle()
        val second = Bundle()
        val firstIntent = Intent().also { AppIconHandover.offer(it, first) }
        val secondIntent = Intent().also { AppIconHandover.offer(it, second) }

        assertSame(first, AppIconHandover.take(firstIntent))
        assertSame(second, AppIconHandover.take(secondIntent))
    }
}
