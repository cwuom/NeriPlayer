package moe.ouom.neriplayer.data.local.refresh

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalLibraryRefreshStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "library.json") }
    private val store by lazy { LocalLibraryRefreshStore(file) }

    @Test
    fun `sources and their files survive a restart`() {
        val state = LocalLibraryRefreshState(
            sources = listOf(
                LocalLibrarySource(treeUri = null, files = mapOf("$MUSIC/\"引号\".mp3" to 12L, "$MUSIC/b.mp3" to 0L)),
                LocalLibrarySource(treeUri = "content://tree/1", files = emptyMap())
            ),
            volumes = setOf("external_primary", "1a2b-3c4d"),
            removedFolders = setOf("$MUSIC/录音")
        )

        store.write(state)

        assertEquals(state, LocalLibraryRefreshStore(file).read())
    }

    @Test
    fun `nothing is remembered before the first scan`() {
        assertEquals(LocalLibraryRefreshState(), store.read())
    }

    @Test
    fun `a damaged record waits for the next scan instead of failing`() {
        file.writeText("""{"sources":[{"files":{"a":""")

        assertEquals(LocalLibraryRefreshState(), store.read())
    }

    @Test
    fun `fields written by a newer version are ignored`() {
        file.writeText("""{"next":{"a":[1]},"sources":[{"tree":"t","mode":2,"files":{"/a":3}}]}""")

        assertEquals(
            LocalLibraryRefreshState(sources = listOf(LocalLibrarySource("t", mapOf("/a" to 3L)))),
            store.read()
        )
    }

    @Test
    fun `scanning a source again replaces only that source`() {
        val device = LocalLibrarySource(treeUri = null, files = mapOf("/a" to 1L))
        val folderSource = LocalLibrarySource(treeUri = "t", files = mapOf("/b" to 1L))
        val rescanned = device.copy(files = mapOf("/a" to 1L, "/c" to 1L))

        val state = LocalLibraryRefreshState().withSource(device).withSource(folderSource).withSource(rescanned)

        assertEquals(listOf(rescanned, folderSource), state.sources)
    }

    @Test
    fun `removing a parent folder replaces what was removed inside it`() {
        val state = LocalLibraryRefreshState()
            .withRemovedFolder("$MUSIC/Live/2024")
            .withRemovedFolder("$MUSIC/Lives")
            .withRemovedFolder("$MUSIC/Live")

        assertEquals(setOf("$MUSIC/Lives", "$MUSIC/Live"), state.removedFolders)
    }

    @Test
    fun `sources share what they have seen and forget it together`() {
        val state = LocalLibraryRefreshState(
            sources = listOf(
                LocalLibrarySource(treeUri = null, files = mapOf("/shared" to 1L, "/device" to 1L)),
                LocalLibrarySource(treeUri = "t", files = mapOf("/shared" to 2L))
            )
        )

        assertEquals(mapOf("/shared" to 2L, "/device" to 1L), state.knownFiles("t"))
        assertEquals(mapOf("/shared" to 1L, "/device" to 1L), state.knownFiles(null))
        assertEquals(state.knownFiles(null).keys, state.knownFiles("never scanned").keys)
        assertEquals(
            listOf(mapOf("/device" to 1L), emptyMap()),
            state.withoutFiles(setOf("/shared")).sources.map { it.files }
        )
    }
}
