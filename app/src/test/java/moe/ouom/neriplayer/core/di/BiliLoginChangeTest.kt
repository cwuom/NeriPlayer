package moe.ouom.neriplayer.core.di

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class BiliLoginChangeTest {
    @Test
    fun `starting the app with a saved login is not a new login`() = runTest {
        assertEquals(emptyList<String>(), biliLogins(flowOf(session("saved"), session("saved") + ("buvid3" to "x"))).toList())
    }

    @Test
    fun `signing in and switching the account are new logins and signing out is not`() = runTest {
        assertEquals(listOf("first"), biliLogins(flowOf(emptyMap(), session("first"))).toList())
        assertEquals(
            listOf("again", "other"),
            biliLogins(flowOf(session("saved"), emptyMap(), session("again"), session("other"))).toList()
        )
    }

    private fun session(value: String) = mapOf("SESSDATA" to value)
}
