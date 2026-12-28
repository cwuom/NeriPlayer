package moe.ouom.neriplayer.ui.screen.local

import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** 把文件夹里的歌都移出本地库时，这个文件夹也不再自动扫描 */
class LocalFolderEmptiedTest {
    private val songs = List(3) { SongItem(it + 1L, "Song $it", "Artist", "Album", 1L, 1_000L, null) }

    @Test
    fun `a folder is given up only when every song in it goes`() {
        assertEquals(FOLDER, folderEmptiedBy(folderWith(songs[0], songs[1]), listOf(songs[1], songs[0])))
        assertEquals(null, folderEmptiedBy(folderWith(songs[0], songs[1]), listOf(songs[0])))
        assertEquals("one of the chosen songs has left by itself", FOLDER, folderEmptiedBy(folderWith(songs[0]), songs.take(2)))
        assertEquals("an album has no folder", null, folderEmptiedBy(folderWith(songs[0], path = null), listOf(songs[0])))
    }

    @Test
    fun `a song found while the question was open keeps the folder, although the number is the same`() {
        assertEquals(null, folderEmptiedBy(folderWith(songs[0], songs[2]), listOf(songs[0], songs[1])))
    }

    private fun folderWith(vararg found: SongItem, path: String? = FOLDER) = LocalSongCollection(
        key = "folder", coverKey = "folder", coverSongs = emptyList(), title = "Folder", subtitle = "", metaItems = emptyList(),
        songs = found.toList(), entries = emptyList(), searchPlaceholder = "", emptyText = "", folderPath = path
    )

    private companion object {
        const val FOLDER = "/music/Folder"
    }
}
