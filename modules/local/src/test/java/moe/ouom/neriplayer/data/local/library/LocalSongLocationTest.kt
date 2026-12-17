package moe.ouom.neriplayer.data.local.library

import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalSongLocationTest {

    @Test
    fun `absolute path and file uri resolve to the same directory`() {
        assertEquals(
            "/storage/emulated/0/Music/Album",
            parentDirectory(localReferenceFilePath("/storage/emulated/0/Music/Album/01.flac", TEST_PRIMARY_ROOT)!!)
        )
        assertEquals(
            "/storage/emulated/0/Music/专辑 A/01.flac",
            localReferenceFilePath(
                "file:///storage/emulated/0/Music/%E4%B8%93%E8%BE%91%20A/01.flac",
                TEST_PRIMARY_ROOT
            )
        )
    }

    @Test
    fun `primary storage aliases collapse to one root`() {
        assertEquals(
            "/storage/emulated/0/Music/a.mp3",
            localReferenceFilePath("/sdcard/Music/a.mp3", TEST_PRIMARY_ROOT)
        )
        assertEquals(
            "/storage/emulated/0/Music",
            normalizeDirectoryPath("/storage/self/primary//Music/", TEST_PRIMARY_ROOT)
        )
    }

    @Test
    fun `saf tree document id carries the real path`() {
        val reference = "content://com.android.externalstorage.documents/tree/primary%3AMusic" +
            "/document/primary%3AMusic%2FAlbum%2F01%20Intro.flac"
        assertEquals(
            "/storage/emulated/0/Music/Album/01 Intro.flac",
            localReferenceFilePath(reference, TEST_PRIMARY_ROOT)
        )
        assertEquals(
            "/storage/1A2B-3C4D/Music/a.mp3",
            localReferenceFilePath(
                "content://com.android.externalstorage.documents/document/1A2B-3C4D%3AMusic%2Fa.mp3",
                TEST_PRIMARY_ROOT
            )
        )
    }

    @Test
    fun `opaque provider ids fall back to the indexed directory`() {
        val song = localSong("content://media/external/audio/media/42").copy(localFilePath = null)
        assertNull(localSongDirectory(song, primaryRoot = TEST_PRIMARY_ROOT))
        assertEquals(
            "/storage/emulated/0/Music/Album",
            localSongDirectory(song, LocalTrackTags(directory = "/sdcard/Music/Album/"), TEST_PRIMARY_ROOT)
        )
    }

    @Test
    fun `storage volumes are recognised as single levels`() {
        assertEquals("/storage/emulated/0", storageVolumeRoot("/storage/emulated/0/Music"))
        assertEquals("/storage/1A2B-3C4D", storageVolumeRoot("/storage/1A2B-3C4D"))
        assertEquals("/data", storageVolumeRoot("/data/media/0"))
    }

    @Test
    fun `natural order compares digit runs by value`() {
        val names = listOf("10.mp3", "2.mp3", "Track 11", "track 2", "01 Intro", "1 Intro")
        assertEquals(
            listOf("01 Intro", "1 Intro", "2.mp3", "10.mp3", "track 2", "Track 11"),
            names.sortedWith(NaturalNameOrder)
        )
    }

    @Test
    fun `granted folders resolve to the directory their songs are listed under`() {
        fun directoryOf(tree: String) =
            localTreeDirectory("content://com.android.externalstorage.documents/tree/$tree", TEST_PRIMARY_ROOT)

        assertEquals("/storage/emulated/0/Music/专辑", directoryOf("primary%3AMusic%2F%E4%B8%93%E8%BE%91"))
        assertEquals("/storage/emulated/0", directoryOf("primary%3A"))
        assertEquals("/storage/emulated/0/Documents/Songs", directoryOf("home%3ASongs"))
        assertEquals("/storage/1A2B-3C4D/Music", directoryOf("1A2B-3C4D%3AMusic"))
        assertEquals("/storage/emulated/0/Music", directoryOf("primary%3AMusic/document/primary%3AMusic%2Fa.mp3"))
        assertNull(directoryOf("broken"))
        assertNull(localTreeDirectory("content://com.example.cloud/tree/primary%3AMusic", TEST_PRIMARY_ROOT))
        assertNull(localTreeDirectory("/storage/emulated/0/Music", TEST_PRIMARY_ROOT))
    }
}
