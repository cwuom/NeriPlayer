package moe.ouom.neriplayer.activity.auth.mod

import android.app.Activity
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = android.app.Application::class, sdk = [35])
class ModWebLoginContractTest {
    private val contract = ModWebLoginContract()

    @Test
    fun cookiesSurviveTheWayBack() {
        val answer = ModWebLoginAnswer(mapOf("a" to "1", "b" to "=;"), "https://example.com/home", "agent", "7")
        val received = contract.parseResult(Activity.RESULT_OK, ModWebLoginContract.result(answer))
        assertEquals(answer.cookies, received?.cookies)
        assertEquals(answer.url to answer.userAgent, received?.url to received?.userAgent)
        assertEquals("7", received?.attempt)
    }

    @Test
    fun thePageKnowsWhichAttemptItBelongsTo() {
        val page = ModWebLoginPage("Demo", "https://example.com/login", listOf("token"), listOf("example.com"), "7", lan = true)
        val opened = ModWebLoginContract.page(contract.createIntent(ApplicationProvider.getApplicationContext(), page))
        assertEquals(listOf(page.title, page.url, page.done, page.hosts, "7", true), opened?.run { listOf(title, url, done, hosts, attempt, lan) })
    }

    @Test
    fun leavingThePageIsNoAnswer() {
        assertNull(contract.parseResult(Activity.RESULT_CANCELED, null))
        assertNull(contract.parseResult(Activity.RESULT_OK, Intent()))
        assertNull(ModWebLoginContract.page(Intent()))
    }
}
