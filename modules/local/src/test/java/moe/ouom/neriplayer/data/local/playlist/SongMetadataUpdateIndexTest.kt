package moe.ouom.neriplayer.data.local.playlist

import com.google.gson.Gson
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.refresh.MUSIC
import moe.ouom.neriplayer.data.local.refresh.fileSong
import moe.ouom.neriplayer.data.local.refresh.mediaStoreUri
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SongMetadataUpdateIndexTest : LocalPlaylistRepositoryTestSupport() {
    private val old = fileSong("$MUSIC/A.flac", mediaStoreUri(1))
    private val other = fileSong("$MUSIC/B.flac", mediaStoreUri(1))
    private val rename = SongMetadataUpdate(other, other.copy(name = "edited"))
    private val index = SongMetadataUpdateIndex(listOf(rename))

    @Test
    fun `manual rename does not change a stale copy in another playlist`() = runTest {
        val mix = LocalPlaylist(
            id = 1L, name = "Mix", songs = mutableListOf(old), modifiedAt = 1_000L,
            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
        )
        val current = mix.copy(id = 2L, name = "Library", songs = mutableListOf(old.copy(mediaUri = mediaStoreUri(2)), other))
        val file = File(tempFolder.root, "playlists.json")
        file.writeText(Gson().toJson(listOf(mix, current)))
        val repository = LocalPlaylistRepository.createForTest(mockContext(), file)
        repository.updateSongMetadata(other, other.copy(customName = "edited"))

        val playlists = repository.playlists.value.associateBy { it.id }
        assertEquals("edited", playlists.getValue(2L).songs.single { it.localFilePath == other.localFilePath }.customName)
        val untouched = playlists.getValue(1L).songs.single()
        assertEquals(old.id, untouched.id)
        assertEquals(old.localFilePath, untouched.localFilePath)
        assertNull(untouched.customName)
    }

    @Test
    fun `an old playlist does not inherit the tags of a reused media row`() {
        assertNotEquals(other.identity(), old.identity())
        assertNull(index.find(old))
        assertSame(rename, index.find(other))
        assertSame(rename, index.find(fileSong(null, mediaStoreUri(1))))
    }

    @Test
    fun `even an identity match cannot override a different absolute path`() {
        val stale = old.copy(id = other.id)
        assertEquals(other.identity(), stale.identity())
        assertNull(index.find(stale))

        val current = old.copy(mediaUri = mediaStoreUri(2))
        val update = SongMetadataUpdate(current, current.copy(name = "retagged"))
        assertSame(update, SongMetadataUpdateIndex(listOf(update, rename)).find(stale))
    }

    @Test
    fun `a local copy still updates the matching online song`() {
        val local = other.copy(sourceStableKey = "373|netease|")
        val remote = local.copy(mediaUri = null, localFilePath = null, channelId = "netease", album = "Album")
        val update = SongMetadataUpdate(local, local.copy(name = "edited"))
        assertSame(update, SongMetadataUpdateIndex(listOf(update)).find(remote))
    }
}
