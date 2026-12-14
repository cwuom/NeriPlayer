package moe.ouom.neriplayer.platform.youtube.auth

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeCookieRotationState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class YouTubeCookieRotationStateStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val preferences = context.getSharedPreferences("youtube_cookie_rotation_state", Context.MODE_PRIVATE)

    @After
    fun clearPreferences() {
        preferences.edit(commit = true) { clear() }
    }

    @Test
    fun rejectionsCountedAgainstTheOldEndpointDoNotDelayTheFirstRotationAfterUpgrade() {
        // 旧版本对着 accounts.google.com 攒下的 401 连败, 已经退避到小时级
        preferences.edit(commit = true) {
            putLong("last_rotated_at_ms", 42_000L)
            putLong("rotation_interval_ms", 600_000L)
            putInt("consecutive_rejections", 12)
        }

        val state = SharedPreferencesYouTubeCookieRotationStateStore(context).read()

        assertEquals(YouTubeCookieRotationState(42_000L, 600_000L, 0), state)
    }

    @Test
    fun rejectionsAgainstTheCurrentEndpointSurviveARestart() {
        val store = SharedPreferencesYouTubeCookieRotationStateStore(context)
        store.write(YouTubeCookieRotationState(42_000L, 600_000L, 5))

        assertEquals(5, SharedPreferencesYouTubeCookieRotationStateStore(context).read().consecutiveRejections)
    }
}
