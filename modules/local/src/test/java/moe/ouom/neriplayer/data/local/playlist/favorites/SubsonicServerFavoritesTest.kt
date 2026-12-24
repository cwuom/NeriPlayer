package moe.ouom.neriplayer.data.local.playlist.favorites

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SubsonicServerFavoritesTest {
    @Test
    fun `an account that was added twice is synced once`() {
        val context = RuntimeEnvironment.getApplication()
        val accounts = SubsonicAccounts(context) { context.getSharedPreferences("servers", Context.MODE_PRIVATE) }
        val home = "http://music.test"
        runBlocking {
            accounts.save(SubsonicProfile("off", "Off", home, "anna", enabled = false), "secret")
            accounts.save(SubsonicProfile("first", "Home", home, "anna"), "secret")
            accounts.save(SubsonicProfile("again", "Home again", home, "anna"), "secret")
            accounts.save(SubsonicProfile("other", "Other user", home, "ben"), "secret")
        }
        val repository = mock(SubsonicRepository::class.java)
        `when`(repository.accounts).thenReturn(accounts)

        val synced = runBlocking { SubsonicServerFavorites { repository }.profileIds.first() }

        assertEquals(listOf("first", "other"), synced)
    }
}
