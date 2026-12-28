package moe.ouom.neriplayer.core.download.metadata

import android.content.Context
import android.content.ContextWrapper
import com.kyant.taglib.PropertyMap
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.tags.EmbeddedMetadataPropertyPlan
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    manifest = Config.NONE,
    instrumentedPackages = ["moe.ouom.neriplayer.data.local.media"],
    shadows = [DownloadedAudioCompanionWriteTest.MediaWriter::class]
)
class DownloadedAudioCompanionWriteTest {
    private class WriteContext : ContextWrapper(RuntimeEnvironment.getApplication()) {
        val companionRequests = mutableListOf<Boolean>()
    }

    @Implements(value = LocalMediaSupport::class, isInAndroidSdk = false)
    class MediaWriter {
        @Implementation
        suspend fun writeEditableMetadata(
            context: Context,
            song: SongItem,
            coverReference: String?,
            writeCover: Boolean,
            writeLyrics: Boolean,
            embeddedPropertyMapOverride: PropertyMap?,
            requiredEmbeddedPropertyKeys: Set<String>,
            persistCompanionSidecars: Boolean,
            embeddedPropertyPlanFactory: ((PropertyMap) -> EmbeddedMetadataPropertyPlan)?,
            writeSongInfo: Boolean
        ): LocalMediaMetadataWriteOutcome {
            check(writeLyrics && !song.matchedLyric.isNullOrBlank())
            (context as WriteContext).companionRequests.add(persistCompanionSidecars)
            return LocalMediaMetadataWriteOutcome.SUCCESS
        }
    }

    @Test
    fun `embedding downloaded lyrics does not request another companion file write`() = runBlocking {
        val context = WriteContext()
        val uri = "content://music/document/song.mp3"
        val audio = StoredEntry("song.mp3", uri, uri, null, 1024L, 0L)
        val song = testSong(73L).copy(matchedLyric = "[00:01.00]line")

        val result = DownloadedAudioTagWriter.write(context, audio, song, null, true)

        assertEquals(DownloadedAudioTagWriteOutcome.SUCCESS, result)
        assertEquals(listOf(false), context.companionRequests)
    }
}
