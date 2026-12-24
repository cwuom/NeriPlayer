package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.together.RoomSongs

class ModSongTest {
    private val ref = ModSongRef("com.example.source", "曲库/42 ?")
    private val modSong = song(ref.audioId, platform = Platform.MOD)

    @Test
    fun modSongsStayOutOfRooms() {
        assertFalse(RoomSongs.isShareable(modSong))
        assertTrue(RoomSongs.isShareable(song("186016")))
    }

    @Test
    fun modSongsKeepAndroidsIdentity() {
        val sync = SongMapping.toSync(modSong)!!
        assertEquals(ref.mediaUri to ref.audioId, sync.mediaUri to sync.audioId)
        assertEquals(ModSongRef.CHANNEL, sync.channelId)
        assertEquals(ref.numericId, sync.id)
        assertEquals("mod:${ref.audioId}", SongMapping.toSong(sync).key)
        // 统计里只剩地址，也要认得出
        assertEquals(modSong.key, SongMapping.toSong(SyncSong(id = ref.numericId, name = "歌", mediaUri = ref.mediaUri)).key)
    }
}
