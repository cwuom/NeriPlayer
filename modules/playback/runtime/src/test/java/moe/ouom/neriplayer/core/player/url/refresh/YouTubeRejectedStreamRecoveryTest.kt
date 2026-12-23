@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.refresh

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class YouTubeRejectedStreamRecoveryTest {
    private val rejected = "https://rr1---sn.googlevideo.com/videoplayback?id=demo&c=WEB_REMIX&pot=bad-token"

    @Test
    fun `a googlevideo 403 carries the rejected stream into recovery so the resolver can switch clients`() {
        val recovery = resolveYouTubePlaybackRecoveryStrategy(httpFailure(403), isOfflineCache = false)

        assertEquals(rejected, recovery?.rejectedStreamUrl)
    }

    @Test
    fun `other bad statuses and causes without a response leave the stream unreported`() {
        assertNull(resolveYouTubePlaybackRecoveryStrategy(httpFailure(404), isOfflineCache = false)?.rejectedStreamUrl)
        assertNull(
            resolveYouTubePlaybackRecoveryStrategy(
                PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT),
                isOfflineCache = false
            )?.rejectedStreamUrl
        )
    }

    @Test
    fun `a mod hears which address failed unless the phone was just not connected`() {
        assertEquals(ModRejectedUrl("https://cdn/a", 403), rejectedUrlOf(httpFailure(403), "https://cdn/a"))
        val broken = PlaybackException("broken", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
        assertEquals(ModRejectedUrl("https://cdn/a"), rejectedUrlOf(broken, "https://cdn/a"))
        assertNull(rejectedUrlOf(broken, null))
        for (code in listOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)) {
            assertNull(rejectedUrlOf(PlaybackException("offline", null, code), "https://cdn/a"))
        }
    }

    private fun httpFailure(code: Int): PlaybackException {
        val cause = HttpDataSource.InvalidResponseCodeException(
            code, "status $code", null, emptyMap(), DataSpec(Uri.parse(rejected)), ByteArray(0)
        )
        return PlaybackException("http $code", cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }
}
