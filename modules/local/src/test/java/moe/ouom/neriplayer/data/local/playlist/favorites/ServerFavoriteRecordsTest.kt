package moe.ouom.neriplayer.data.local.playlist.favorites

import android.content.SharedPreferences
import java.io.IOException
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.testing.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerFavoriteRecordsTest {
    private val home = "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791"
    private val other = "1c6f0a52-7f0d-4f0a-9e0c-3a5d0b9f2f10"
    private val preferences = InMemorySharedPreferences()
    private val records = ServerFavoriteRecords { preferences }

    private fun song(id: String, profileId: String = home): SongItem = ServerSongRef(profileId, id).let { ref ->
        SongItem(id = ref.numericId, name = id, artist = "", album = "", albumId = 0L, durationMs = 1L,
            coverUrl = null, mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
    }

    private fun favorites(vararg songs: SongItem) = listOf(
        LocalPlaylist(id = FavoritesPlaylist.SYSTEM_ID, name = "Favorites", songs = songs.toMutableList()),
        LocalPlaylist(id = 5L, name = "Mix", songs = mutableListOf(song("mix")))
    )

    private fun taps(profileId: String = home) = records.read(profileId).taps

    @Test
    fun `nothing is noted while the sync is off`() {
        records.record(favorites(song("a")), favorites(), byUser = true)
        assertTrue(preferences.all.isEmpty())
    }

    @Test
    fun `the last tap on each song counts and servers are kept apart`() {
        records.start()
        records.record(favorites(song("a")), favorites(song("a"), song("b"), song("x", other)), byUser = true)
        records.record(favorites(song("a"), song("b")), favorites(song("b")), byUser = true)
        records.record(favorites(song("b")), favorites(), byUser = true)

        assertEquals(mapOf("a" to false, "b" to false), taps())
        assertEquals(mapOf("x" to true), taps(other))
        // 重新启动后还在
        assertEquals(taps(), ServerFavoriteRecords { preferences }.read(home).taps)
    }

    @Test
    fun `a change that was not made here cancels the earlier tap`() {
        records.start()
        records.record(favorites(song("a")), favorites(), byUser = true)
        records.record(favorites(), favorites(song("a"), song("b")), byUser = false)
        records.record(favorites(song("a"), song("b")), favorites(song("a")), byUser = false)
        assertEquals(emptyMap<String, Boolean>(), taps())
    }

    @Test
    fun `new song details are not a removal`() {
        records.start()
        val replaced = song("a").copy(mediaUri = "content://media/external/audio/media/7", channelId = "local", audioId = null)
        records.record(favorites(song("a"), song("b")), favorites(replaced, song("b")), byUser = true)
        assertEquals(emptyMap<String, Boolean>(), taps())
    }

    @Test
    fun `an answer settles only the tap it was for`() {
        records.start()
        records.record(favorites(song("a"), song("b")), favorites(), byUser = true)
        records.record(favorites(), favorites(song("b")), byUser = true)
        records.save(home, setOf("a", "b", "c"), held = false)
        records.settle(home, setOf("a", "b"), liked = false)
        assertEquals(mapOf("b" to true), taps())
        assertEquals(setOf("c"), records.read(home).known)

        records.settle(home, setOf("b"), liked = true)
        assertEquals(ServerFavoriteRecord(known = setOf("b", "c")), records.read(home))

        // 点了喜欢，但服务器说没有这首歌
        records.record(favorites(song("b")), favorites(song("b"), song("gone")), byUser = true)
        records.settle(home, setOf("gone"), liked = true, starred = false)
        assertEquals(ServerFavoriteRecord(known = setOf("b", "c")), records.read(home))
    }

    @Test
    fun `forgetting a song keeps the tap on it`() {
        records.start()
        records.record(favorites(song("a")), favorites(), byUser = true)
        records.save(home, setOf("a", "b"), held = true)
        records.forget(home, setOf("a"))
        assertEquals(ServerFavoriteRecord(setOf("b"), mapOf("a" to false), held = true), records.read(home))
    }

    @Test
    fun `records that cannot be saved stop the sync`() {
        val full = object : SharedPreferences by preferences {
            override fun edit(): SharedPreferences.Editor =
                object : SharedPreferences.Editor by preferences.edit() { override fun commit() = false }
        }
        assertTrue(runCatching { ServerFavoriteRecords { full }.save(home, setOf("a"), held = true) }.exceptionOrNull() is IOException)
    }

    @Test
    fun `clearing forgets everything and stops noting taps`() {
        records.start()
        records.save(home, setOf("a"), held = true)
        records.record(favorites(song("a")), favorites(), byUser = true)
        assertEquals(ServerFavoriteRecord(setOf("a"), mapOf("a" to false), held = true), records.read(home))

        records.clear()
        records.record(favorites(song("b")), favorites(), byUser = true)
        assertEquals(ServerFavoriteRecord(), records.read(home))
    }
}
