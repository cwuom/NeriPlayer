package moe.ouom.neriplayer.ui.viewmodel.mod

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModExplorePage
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.audio.ModListType
import moe.ouom.neriplayer.mod.audio.ModPage
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModSongPage
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.mod.source.ModTargetPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class ModBrowseViewModelTest {
    /** 来源的每一页，翻过头以后一直重复最后一页 */
    private var pages = listOf(listOf(1L, 2L), listOf(3L, 4L), listOf(5L, 6L))
    private var hidden = setOf<Long>()
    private var offline = false
    private var questions = 0
    private val searched = mutableListOf<String>()
    private val catalog = mock(ModCatalog::class.java, Answer { call ->
        if (call.method.name != "search") return@Answer RETURNS_DEFAULTS.answer(call)
        if (offline) throw IOException("offline")
        searched += "${call.arguments[1]} ${call.arguments[2]}"
        val ids = pages[((call.arguments[2] as Int) - 1).coerceAtMost(pages.lastIndex)]
        val kind = call.arguments[3] as ModListKind?
        ModPage(if (kind == null) ModItems(ids.map(::song)) else ModItems(albums = ids.map { ModAlbum("a.b", "$it", kind.id) }), hasMore = true)
    })

    @Suppress("UNCHECKED_CAST")
    private val lists = mock(ModLists::class.java, Answer { call ->
        when (call.method.name) {
            "query" -> "${call.arguments[1]}${++questions}"
            "search" -> (call.arguments[2] as List<SongItem>).filterNot { it.id in hidden }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })
    private val vm by lazy { ModBrowseViewModel(catalog, lists, MutableSharedFlow(), mock(ModCollections::class.java)) }
    private val state get() = vm.state.value

    private fun song(id: Long) = SongItem(id, "song $id", "artist", "album", 1L, 1_000L, null, audioId = id.toString())

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun aPageThatWasFilteredAwayDoesNotEndTheList() {
        hidden = setOf(1L, 2L, 3L, 4L)
        vm.show(ModBrowseRequest.Search("a.b", "word"))
        assertTrue("the first page is empty, the next ones may not be", state.songs.isEmpty() && state.hasMore)
        vm.loadMore()
        assertTrue(state.songs.isEmpty() && state.hasMore)
        vm.loadMore()
        assertEquals(listOf(5L, 6L), state.songs.map { it.id })
        assertTrue(state.hasMore)
        vm.loadMore()
        assertFalse("the source only repeats its last page", state.hasMore)
        assertEquals(listOf(5L, 6L), state.songs.map { it.id })

        vm.refresh()
        assertTrue("a refresh starts counting anew", state.hasMore)
    }

    @Test
    fun allPagesOfOneSearchUseTheSameWords() {
        vm.show(ModBrowseRequest.Search("a.b", "word"))
        vm.loadMore()
        offline = true
        vm.loadMore()
        assertTrue(state.error != null)
        offline = false
        vm.retry()
        assertEquals(listOf("word1 1", "word1 2", "word1 3"), searched)
        vm.refresh()
        assertEquals("word2 1", searched.last())
    }

    @Test
    fun everyKindIsItsOwnListWithItsOwnPages() {
        vm.show(ModBrowseRequest.Search("a.b", "word"))
        vm.show(ModBrowseRequest.Search("a.b", "word", ModListKind("albums", type = "albums")))
        vm.loadMore()
        assertEquals(listOf("1", "2", "3", "4"), state.items.albums.map { it.id })
        assertTrue("songs of the other kind are gone", state.songs.isEmpty())
        assertTrue(state.hasContent && state.hasMore)
    }

    @Test
    fun exploreKeepsTurningPagesUntilNothingIsNew() = runTest {
        val catalog = mock(ModCatalog::class.java)
        fun section(id: String) = ModExploreSection(id, ModItems(listOf(song(1L))), type = ModListType.Songs)
        `when`(catalog.explore("a.b", "pop", 1)).thenReturn(ModExplorePage(listOf(section("one")), hasMore = true))
        `when`(catalog.explore("a.b", "pop", 2)).thenReturn(ModExplorePage(listOf(section("one"), section("two")), hasMore = true))
        `when`(catalog.explore("a.b", "pop", 3)).thenReturn(ModExplorePage(listOf(section("two")), hasMore = true))
        val vm = ModBrowseViewModel(catalog, lists, MutableSharedFlow(), mock(ModCollections::class.java))
        vm.show(ModBrowseRequest.Explore("a.b", "pop"))
        vm.loadMore()
        assertEquals(listOf("one", "two"), vm.state.value.sections.map { it.id })
        assertTrue(vm.state.value.hasMore)
        vm.loadMore()
        assertFalse("the source repeats itself", vm.state.value.hasMore)
        assertEquals(2, vm.state.value.sections.size)
    }

    @Test
    fun aTagWithOneSectionGrowsUntilNothingIsNew() = runTest {
        val catalog = mock(ModCatalog::class.java)
        fun page(vararg ids: String) = ModExplorePage(listOf(ModExploreSection("Pop", ModItems(albums = ids.map { ModAlbum("a.b", it, it) }), id = "pop")), hasMore = true)
        `when`(catalog.explore("a.b", "pop", 1)).thenReturn(page("1", "2"))
        `when`(catalog.explore("a.b", "pop", 2)).thenReturn(page("2", "3"))
        `when`(catalog.explore("a.b", "pop", 3)).thenReturn(page("3"))
        val vm = ModBrowseViewModel(catalog, lists, MutableSharedFlow(), mock(ModCollections::class.java))
        vm.show(ModBrowseRequest.Explore("a.b", "pop"))
        vm.loadMore()
        fun shown() = vm.state.value.onlySection?.items?.albums?.map { it.id }
        assertEquals(listOf("1", "2", "3"), shown())
        assertTrue(vm.state.value.hasMore)
        vm.loadMore()
        assertFalse(vm.state.value.hasMore)
        assertEquals(listOf("1", "2", "3"), shown())
    }

    @Test
    fun anAlbumShowsWhatItsPageAdds() = runTest {
        val catalog = mock(ModCatalog::class.java)
        val link = ModAlbum("a.b", "9", "From a menu")
        val full = link.copy(title = "Real title", description = "About", songCount = 3)
        `when`(catalog.albumSongs(link, 1)).thenReturn(ModSongPage(listOf(song(1L)), hasMore = true, album = full))
        `when`(catalog.albumSongs(full, 2)).thenReturn(ModSongPage(listOf(song(2L)), hasMore = false, album = full))
        val vm = ModBrowseViewModel(catalog, lists, MutableSharedFlow(), mock(ModCollections::class.java))
        vm.show(ModBrowseRequest.Album(link))
        vm.loadMore()
        assertEquals(full, vm.state.value.album)
        assertEquals(listOf(1L, 2L), vm.state.value.songs.map { it.id })
    }

    @Test
    fun everySourceKeepsItsOwnWords() = runTest {
        val words = ModSearchWords { source, query -> "$source $query ${++questions}" }
        assertEquals("a x 1", words.of("a", "x", page = 1))
        assertEquals("b x 2", words.of("b", "x", page = 1))
        assertEquals("a x 1", words.of("a", "x", page = 2))
        assertEquals("another search", "a y 3", words.of("a", "y", page = 2))
        assertEquals("a y 4", words.of("a", "y", page = 1))
    }

    @Test
    fun theLibraryFollowsWhatWasJustEdited() = runTest {
        val catalog = mock(ModCatalog::class.java)
        var songs = 3
        `when`(catalog.playlists("a.b")).thenAnswer { listOf(ModPlaylist("a.b", "1", "我的", songCount = songs)) }
        val edited = MutableSharedFlow<String>()
        val vm = ModBrowseViewModel(catalog, lists, edited, mock(ModCollections::class.java))
        fun shown() = vm.state.value.playlists.single().songCount
        vm.show(ModBrowseRequest.Playlists("a.b"))
        songs = 2
        edited.emit("other.mod")
        assertEquals("another mod changed nothing here", 3, shown())
        edited.emit("a.b")
        assertEquals(2, shown())
    }

    /** 页面拆掉重搭、模组还没读出来，都不是换了版本 */
    @Test
    fun anotherVersionOrAccountLoadsTheSameListAgain() = runTest {
        val catalog = mock(ModCatalog::class.java)
        var asked = 0
        var offline = false
        `when`(catalog.playlists("a.b")).thenAnswer {
            asked++
            if (offline) throw IOException("offline") else listOf(ModPlaylist("a.b", "1", "我的"))
        }
        val vm = ModBrowseViewModel(catalog, lists, MutableSharedFlow(), mock(ModCollections::class.java))
        val loads = listOf(null, "1/me", null, "1/me", "2/me", "2/you", "2/you").map { owner ->
            vm.show(ModBrowseRequest.Playlists("a.b"), owner)
            asked
        }
        assertEquals(listOf(1, 1, 1, 1, 2, 3, 3), loads)
        assertTrue(vm.state.value.hasContent)
        offline = true
        vm.show(ModBrowseRequest.Playlists("a.b"), "2/me")
        assertFalse("the lists of another account are gone", vm.state.value.hasContent)
        assertTrue(vm.state.value.error != null)
        vm.retry()
        assertEquals("and can be asked for again", 5, asked)
    }

    @Test
    fun savedAlbumsAreLoadedPageByPage() {
        fun album(id: String) = ModTarget("a.b", ModTargetKind.Album, id, "album $id")
        val asked = mutableListOf<String>()
        val collections = mock(ModCollections::class.java, Answer { call ->
            asked += "${call.method.name} ${call.arguments[0]} ${call.arguments[1]}"
            // 第三页又从头给了一遍
            val items = if (call.arguments[1] == 2) listOf("2", "3") else listOf("1", "2")
            ModTargetPage(items.map(::album), hasMore = true)
        })
        val vm = ModBrowseViewModel(catalog, lists, MutableSharedFlow(), collections)
        fun shown() = vm.state.value.targets.map { it.id }
        vm.show(ModBrowseRequest.Saved("a.b", ModTargetKind.Album))
        assertTrue(vm.state.value.hasContent)
        vm.loadMore()
        assertEquals(listOf("1", "2", "3"), shown())
        vm.loadMore()
        assertEquals(listOf("1", "2", "3"), shown())
        assertFalse("nothing new came", vm.state.value.hasMore)
        vm.show(ModBrowseRequest.Saved("a.b", ModTargetKind.Artist))
        assertEquals(listOf("albums a.b 1", "albums a.b 2", "albums a.b 3", "artists a.b 1"), asked)
        assertEquals("the albums are not left behind", listOf("1", "2"), shown())
    }

    @Test
    fun anOpenPlaylistShowsWhatWasJustPutIntoIt() = runTest {
        val catalog = mock(ModCatalog::class.java)
        val mine = ModPlaylist("a.b", "1", "我的")
        var ids = listOf(1L)
        `when`(catalog.playlistSongs(mine, 1)).thenAnswer { ModSongPage(ids.map(::song), hasMore = false) }
        val edited = MutableSharedFlow<String>()
        val vm = ModBrowseViewModel(catalog, lists, edited, mock(ModCollections::class.java))
        vm.show(ModBrowseRequest.Songs(mine))
        ids = listOf(1L, 2L)
        edited.emit("other.mod")
        assertEquals(listOf(1L), vm.state.value.songs.map { it.id })
        edited.emit("a.b")
        assertEquals(listOf(1L, 2L), vm.state.value.songs.map { it.id })
    }
}
