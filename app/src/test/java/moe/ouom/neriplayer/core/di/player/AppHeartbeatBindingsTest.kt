package moe.ouom.neriplayer.core.di.player

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AppHeartbeatBindingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val song = SongItem(1L, "Track", "Alice / Bob", "Album", 0L, 100L, null)

    @Test
    fun songNoticeUsesTheSkipLimitWithoutCountingTheRelease() {
        val entry = DislikeEntry("netease:1", DislikeKind.SONG, suppressCount = 2, suppressUsed = 3)
        assertEquals(
            context.getString(CoreCommonR.string.heartbeat_dislike_released_song, "Track", 2),
            heartbeatReleaseMessage(context, song, entry),
        )
        assertNull(heartbeatReleaseMessage(context, song, entry.copy(suppressCount = null)))
    }

    @Test
    fun artistNoticeUsesTheMarkedArtistOrFallsBackToTheTrackCredits() {
        val entry = DislikeEntry("artist:alice", DislikeKind.ARTIST, suppressCount = 3, title = "Alice")
        val label = CoreCommonR.string.heartbeat_dislike_released_artist
        assertEquals(context.getString(label, "Alice", 3, "Track"), heartbeatReleaseMessage(context, song, entry))
        for (title in listOf(null, " ")) {
            assertEquals(
                context.getString(label, "Alice / Bob", 3, "Track"),
                heartbeatReleaseMessage(context, song, entry.copy(title = title)),
            )
        }
    }
}
