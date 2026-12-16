package moe.ouom.neriplayer.data.local.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFolderTreeBuilderTest {

    @Test
    fun `empty chain above the music folders is collapsed`() {
        val tree = buildLocalFolderTree(
            listOf(
                localSong("/storage/emulated/0/Music/A/2.mp3"),
                localSong("/storage/emulated/0/Music/A/10.mp3"),
                localSong("/storage/emulated/0/Music/B/1.mp3")
            ),
            ::directoryOfPath
        )

        val root = tree.root!!
        assertEquals("/storage/emulated/0/Music", root.path)
        assertEquals(listOf("A", "B"), root.children.map { it.name })
        assertEquals(listOf("2.mp3", "10.mp3"), root.children.first().songs.map { it.localFileName })
        assertEquals(3, root.totalSongCount)
    }

    @Test
    fun `single leaf folder stays visible instead of becoming the root`() {
        val tree = buildLocalFolderTree(
            listOf(localSong("/storage/emulated/0/Music/a.mp3"), localSong("/storage/emulated/0/Music/b.mp3")),
            ::directoryOfPath
        )

        val root = tree.root!!
        assertEquals("/storage/emulated/0", root.path)
        assertEquals(listOf("Music"), root.children.map { it.name })
    }

    @Test
    fun `folder with its own songs is not skipped`() {
        val tree = buildLocalFolderTree(
            listOf(
                localSong("/storage/emulated/0/Music/loose.mp3"),
                localSong("/storage/emulated/0/Music/Album/CD1/01.flac"),
                localSong("/storage/emulated/0/Music/Album/CD2/01.flac")
            ),
            ::directoryOfPath
        )

        val root = tree.root!!
        assertEquals("/storage/emulated/0/Music", root.path)
        assertEquals(listOf("loose.mp3", "01.flac", "01.flac"), root.allSongs().map { it.localFileName })
        val album = tree.find("/storage/emulated/0/Music/Album")!!
        assertEquals(listOf("CD1", "CD2"), album.children.map { it.name })
        assertEquals(
            listOf("/storage/emulated/0/Music", "/storage/emulated/0/Music/Album", "/storage/emulated/0/Music/Album/CD2"),
            tree.pathFromRoot("/storage/emulated/0/Music/Album/CD2").map { it.path }
        )
    }

    @Test
    fun `several volumes share a virtual top`() {
        val tree = buildLocalFolderTree(
            listOf(
                localSong("/storage/emulated/0/Music/A/1.mp3"),
                localSong("/storage/1A2B-3C4D/Songs/1.mp3")
            ),
            ::directoryOfPath
        )

        val root = tree.root!!
        assertEquals(LOCAL_FOLDER_TREE_TOP_PATH, root.path)
        assertEquals(listOf("/storage/1A2B-3C4D", "/storage/emulated/0"), root.children.map { it.path })
        assertSame(root.children.first(), tree.pathFromRoot("/storage/1A2B-3C4D")[1])
    }

    @Test
    fun `songs without a resolvable directory are reported separately`() {
        val opaque = localSong("content://media/external/audio/media/7").copy(localFilePath = null)
        val tree = buildLocalFolderTree(listOf(opaque), ::directoryOfPath)

        assertNull(tree.root)
        assertEquals(listOf(opaque), tree.unresolvedSongs)
        assertTrue(tree.pathFromRoot("/storage/emulated/0").isEmpty())
    }
}
