package moe.ouom.neriplayer.data.local.playlist

import android.content.ContentResolver
import android.database.MatrixCursor
import android.media.MediaFormat
import android.net.Uri
import com.google.gson.Gson
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaExtractor
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LocalPlaylistBulkDurationTest : LocalPlaylistRepositoryTestSupport() {
    private val resolver = mock(ContentResolver::class.java)

    @Test
    fun `one query only fills durations for unique rows matching the original path`() = runTest {
        val songs = (1..5).map { indexed(it) } + indexed(6).copy(mediaUri = indexed(1).mediaUri)
        doAnswer { call ->
            val projection = call.getArgument<Array<String>>(1)
            MatrixCursor(projection).apply {
                fun row(id: Int, duration: Long, path: String?) {
                    val values = mapOf("_id" to id, "duration" to duration, "_data" to path)
                    addRow(projection.map(values::get))
                }
                row(1, 117_000L, songs[0].localFilePath)
                row(2, 9_000L, "/Music/Decoy.flac")
                row(3, 9_000L, null)
                row(4, 117_000L, songs[3].localFilePath)
                row(4, 9_000L, "/Music/Other.flac")
            }
        }.`when`(resolver).query(any(), any(), any(), any(), any())

        val result = refresh(songs)

        assertEquals(listOf(songs.first().copy(durationMs = 117_000L)) + songs.drop(1), result)
        verify(resolver).query(any(), any(), any(), any(), any())
    }

    @Test
    fun `a provider omitting the path column does not trigger per song lookups`() = runTest {
        val songs = listOf(indexed(1), indexed(2))
        doAnswer {
            MatrixCursor(arrayOf("_id", "duration")).apply { addRow(arrayOf(1, 9_000L)) }
        }.`when`(resolver).query(any(), any(), any(), any(), any())
        assertEquals(songs, refresh(songs))
        verify(resolver).query(any(), any(), any(), any(), any())
    }

    @Test
    fun `a URI only entry can use the duration but cannot transfer it to another file`() = runTest {
        val first = indexed(1).copy(localFilePath = null)
        val other = indexed(2).copy(mediaUri = first.mediaUri)
        doAnswer {
            MatrixCursor(arrayOf("_id", "duration")).apply { addRow(arrayOf(1, 9_000L)) }
        }.`when`(resolver).query(any(), any(), any(), any(), any())
        assertEquals(listOf(first.copy(durationMs = 9_000L), other), refresh(listOf(first, other)))
        verify(resolver).query(any(), any(), any(), any(), any())
    }

    @Test
    fun `duplicate URI only rows cannot supply a duration in either order`() = runTest {
        val songs = (1..2).map { indexed(it).copy(localFilePath = null) }
        doAnswer {
            MatrixCursor(arrayOf("_id", "duration")).apply {
                addRow(arrayOf(1, 9_000L))
                addRow(arrayOf(1, 0L))
                addRow(arrayOf(2, 0L))
                addRow(arrayOf(2, 9_000L))
            }
        }.`when`(resolver).query(any(), any(), any(), any(), any())
        assertEquals(songs, refresh(songs))
        verify(resolver).query(any(), any(), any(), any(), any())
    }

    @Test
    fun `a shared audio id cannot transfer a duration to a different URI only song`() = runTest {
        val first = indexed(1).copy(localFilePath = null, channelId = "local", audioId = "shared")
        val other = indexed(2).copy(localFilePath = null, channelId = "local", audioId = "shared")
        doAnswer {
            MatrixCursor(arrayOf("_id", "duration")).apply { addRow(arrayOf(1, 9_000L)) }
        }.`when`(resolver).query(any(), any(), any(), any(), any())
        assertEquals(listOf(first.copy(durationMs = 9_000L), other), refresh(listOf(first, other)))
    }

    @Test
    fun `a verified MediaStore URI can supply missing duration without filesystem access`() = runTest {
        val saved = indexed(1)
        val format = MediaFormat.createAudioFormat("audio/raw", 8_000, 1).apply {
            setLong(MediaFormat.KEY_DURATION, 117_000_000L)
        }
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(saved.mediaUri), format, byteArrayOf())
        doAnswer {
            MatrixCursor(arrayOf("_id", "duration", "_data")).apply {
                addRow(arrayOf<Any?>(1, null, saved.localFilePath))
            }
        }.`when`(resolver).query(any(), any(), any(), any(), any())

        assertEquals(listOf(saved.copy(durationMs = 117_000L)), refresh(listOf(saved)))
        verify(resolver).query(any(), any(), any(), any(), any())
    }

    @Test
    fun `only a verified file URI with missing duration gets a track probe`() = runTest {
        val original = tempFolder.newFile("original song.wav")
        val first = indexed(1).copy(localFilePath = Uri.fromFile(original).toString())
        val other = indexed(2).copy(localFilePath = Uri.fromFile(tempFolder.newFile("other.wav")).toString())
        val format = MediaFormat.createAudioFormat("audio/raw", 8_000, 1).apply {
            setLong(MediaFormat.KEY_DURATION, 117_000_000L)
        }
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(first.localFilePath), format, byteArrayOf())
        doAnswer {
            MatrixCursor(arrayOf("_id", "duration", "_data")).apply {
                addRow(arrayOf<Any>(1, 0L, original.path))
                addRow(arrayOf<Any>(2, 9_000L, "/Music/Decoy.wav"))
            }
        }.`when`(resolver).query(any(), any(), any(), any(), any())
        assertEquals(listOf(first.copy(durationMs = 117_000L), other), refresh(listOf(first, other)))
        verify(resolver).query(any(), any(), any(), any(), any())
    }

    private fun indexed(id: Int) = localSong(id).copy(
        mediaUri = "content://media/external/audio/media/$id", durationMs = 0L, customName = "Edited $id"
    )

    private suspend fun refresh(songs: List<SongItem>): List<SongItem> {
        val context = mockContext()
        doReturn(resolver).`when`(context).contentResolver
        val playlist = LocalPlaylist(
            1L, "Saved", songs.toMutableList(), 1_000L, songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
        )
        val repository = LocalPlaylistRepository.createForTest(
            context, File(tempFolder.root, "duration.json"),
            storage = RecordingStorage(primary = Gson().toJson(listOf(playlist)))
        )
        repository.refreshMissingLocalSongDurations(songs)
        return requireNotNull(repository.readFastPlaylist(1L)).songs
    }
}
