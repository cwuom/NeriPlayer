package moe.ouom.neriplayer.mod.audio

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 用户在应用里改模组音源的歌单 */
class ModPlaylistEditsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private lateinit var catalog: ModCatalog
    private lateinit var edits: ModPlaylistEdits

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        catalog = ModCatalog(harness.manager, FakeLxPlatforms())
        edits = ModPlaylistEdits(harness.manager, catalog)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install(create: String = "create: async (title) => { lists.push({ id: 'n', title }); return 'n' },") = harness.install(
        neri(
            """
            const songs = [{ id: 1, title: '晴天', artist: '周杰伦' }, { id: 2, title: '晴天 (Live)', artist: '翻唱' }]
            const lists = [{ id: 'mine', title: '我的' }, { id: 'theirs', title: '别人的', editable: false }]
            const inside = []
            neri.source({
              name: 'Demo',
              search: async (query) => songs.filter((it) => query.startsWith(it.title)),
              playlists: async () => lists,
              playlist: async () => inside,
              $create
              add: async (id, added) => { inside.push(...added) },
              remove: async (id, gone) => { for (const song of gone) inside.splice(inside.findIndex((it) => it.id === song.id), 1) },
            })
            """.trimIndent(),
            "permission source"
        )
    )

    private suspend fun titles(playlist: ModPlaylist) = catalog.playlistSongs(playlist, 1).songs.map { it.name }

    @Test
    fun songsFromElsewhereAreLookedUpBeforeTheyAreAdded() = runBlocking {
        val mod = install()
        assertTrue(edits.canCreate(mod) && edits.canAdd(mod) && edits.canRemove(mod))
        val playlist = catalog.playlists(ID).first()
        val own = catalog.search(ID, "晴天 (Live)", 1).songs.single { "Live" in it.name }
        val result = edits.add(playlist, listOf(harness.services.song, harness.services.localSong, own))
        assertEquals(2, result.added)
        assertEquals(listOf(harness.services.localSong), result.missing)
        assertEquals(listOf("晴天", "晴天 (Live)"), titles(playlist))
        edits.remove(playlist, listOf(own))
        assertEquals(listOf("晴天"), titles(playlist))
    }

    @Test
    fun ownPlaylistsAreRenamedAndDeleted() = runBlocking {
        install(
            """
            rename: async (id, { title, description }) => { const list = lists.find((it) => it.id === id); list.title = title; list.group = description },
            delete: async (id) => { lists.splice(lists.findIndex((it) => it.id === id), 1) },
            """.trimIndent()
        )
        val (mine, theirs) = catalog.playlists(ID)
        assertTrue(edits.canRename(mine) && edits.canDelete(mine))
        assertFalse("someone else's", edits.canRename(theirs) || edits.canDelete(theirs))
        edits.rename(mine, "新名字", "我建的")
        val renamed = catalog.playlists(ID).first()
        assertEquals("新名字", renamed.title)
        assertEquals("我建的", renamed.group)
        edits.delete(renamed)
        assertEquals(listOf("theirs"), catalog.playlists(ID).map(ModPlaylist::id))
    }

    @Test
    fun aSourceWithoutTheMethodsOffersNeither() = runBlocking {
        install()
        val mine = catalog.playlists(ID).first()
        assertFalse(edits.canRename(mine) || edits.canDelete(mine))
        assertEquals("", mine.group)
    }

    @Test
    fun aNewPlaylistCanBeUsedRightAway() = runBlocking {
        install()
        val created = edits.create(ID, "新的")
        assertEquals(ModPlaylist(ID, "n", "新的"), created)
        assertEquals(listOf(true, false, true), catalog.playlists(ID).map(ModPlaylist::editable))
    }

    @Test
    fun aSourceOffersOnlyWhatItImplements() = runBlocking {
        val mod = install("create: async () => null,")
        val failure = runCatching { edits.create(ID, "x") }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("create must return the id", failure?.message)
        assertFalse(edits.canAdd(mod.copy(grants = emptySet())))
        assertFalse(edits.canAdd(mod.copy(enabled = false)))
    }
}
