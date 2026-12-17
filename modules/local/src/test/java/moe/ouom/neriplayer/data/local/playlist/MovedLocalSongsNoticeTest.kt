package moe.ouom.neriplayer.data.local.playlist

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@RunWith(AndroidJUnit4::class)
class MovedLocalSongsNoticeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** 每次新建都相当于重启一次应用 */
    private fun notice() = MovedLocalSongsNotice(context)

    @Test
    fun `songs added before the upgrade are announced until the user has seen it`() = runTest {
        notice().recordOnFirstRun(repository(songCount = 3))
        assertEquals(3, notice().movedSongCount.value)

        // 还没打开过页面时又导入了歌曲，数量仍是升级时的
        val afterRestart = notice()
        afterRestart.recordOnFirstRun(repository(songCount = 9))
        assertEquals(3, afterRestart.movedSongCount.value)

        afterRestart.dismiss()
        assertEquals(0, afterRestart.movedSongCount.value)
        val later = notice()
        later.recordOnFirstRun(repository(songCount = 9))
        assertEquals(0, later.movedSongCount.value)
    }

    @Test
    fun `importing songs after a fresh install announces nothing`() = runTest {
        notice().recordOnFirstRun(repository(songCount = 0))

        val later = notice()
        later.recordOnFirstRun(repository(songCount = 5))

        assertEquals(0, later.movedSongCount.value)
    }

    @Test
    fun `playlists that could not be loaded are checked again on the next start`() = runTest {
        notice().recordOnFirstRun(repository(songCount = 0, initialized = false))

        val later = notice()
        later.recordOnFirstRun(repository(songCount = 2))

        assertEquals(2, later.movedSongCount.value)
    }

    private suspend fun repository(songCount: Int, initialized: Boolean = true): LocalPlaylistRepository {
        val songs = (1L..songCount).map { id ->
            SongItem(id = id, name = "s$id", artist = "", album = "", albumId = 0L, durationMs = 0L, coverUrl = null)
        }
        val repository = mock(LocalPlaylistRepository::class.java)
        `when`(repository.awaitInitialized()).thenReturn(initialized)
        `when`(repository.playlists).thenReturn(
            MutableStateFlow(listOf(LocalPlaylist(LocalFilesPlaylist.SYSTEM_ID, "Local Files", songs.toMutableList())))
        )
        return repository
    }
}
