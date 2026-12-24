package moe.ouom.neriplayer.mod.audio

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.manifest.ModListKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 平台能给出的各种列表：分类搜索、带分类的探索页、歌手、专辑和首页分区 */
class ModListingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private lateinit var catalog: ModCatalog

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        catalog = ModCatalog(harness.manager, FakeLxPlatforms())
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install(body: String) = harness.install(
        neri("neri.source({ name: 'Demo',\n$body\n})", "permission source", "permission network *.example.com")
    )

    @Test
    fun aSearchKindDecidesWhatTheListHolds() = runBlocking {
        val mod = install(
            """
            searchKinds: ['songs', 'albums', 'artists', 'playlists', { id: 'words', title: 'Lyrics', type: 'songs' }],
            search: async (query, page, kind) => ({
              items: [{ id: page, title: kind + ' ' + query, name: kind, artist: 'x', date: '2003', detail: '3 albums', badges: ['new'] }, { id: 'bare' }],
              hasMore: page < 2,
            }),
            suggest: async (text) => (text ? [text + ' live', { text: text + ' cover' }, text + ' live', ''] : ['hot']),
            """
        )
        val kinds = mod.contributions.source!!.kinds
        assertEquals(listOf("songs", "albums", "artists", "playlists", "words"), kinds.map(ModListKind::id))
        assertEquals("songs a", catalog.search(ID, "a", 1).songs.single().name)
        val albums = catalog.search(ID, "a", 1, kinds[1])
        assertEquals(ModAlbum(ID, "1", "albums a", artist = "x", date = "2003", badges = listOf(ModBadge("new"))), albums.items.albums.single())
        assertTrue(albums.hasMore && albums.songs.isEmpty())
        assertEquals(ModArtist(ID, "1", "artists", detail = "3 albums"), catalog.search(ID, "a", 1, kinds[2]).items.artists.single())
        assertEquals("playlists a", catalog.search(ID, "a", 2, kinds[3]).items.playlists.single().title)
        assertEquals("words a", catalog.search(ID, "a", 1, kinds[4]).songs.single().name)
        assertEquals(listOf("yes live", "yes cover"), catalog.suggest(ID, "yes"))
        assertEquals(listOf("hot"), catalog.suggest(ID, ""))
    }

    @Test
    fun exploreTakesATagAndAPage() = runBlocking {
        val mod = install(
            """
            tags: ['Pop', { id: 'r', title: 'Rock' }],
            explore: async ({ tag, page }) => ({
              hasMore: page < 3,
              items: [
                { id: 'new', title: tag + ' ' + page, type: 'albums', more: true, items: [{ id: 1, title: 'A' }] },
                { id: 'new', title: 'again', type: 'artists', more: true, items: [{ id: 1, name: 'N' }] },
                { title: 'old way', more: true, items: [{ id: 'p', title: 'P' }] },
                { title: 'nothing', items: [] },
              ],
            }),
            exploreMore: async (section, page) => ({ items: [{ id: page, title: section }], hasMore: true }),
            """
        )
        assertEquals(listOf("Pop", "r"), mod.contributions.source!!.tags.map { it.id })
        val first = catalog.explore(ID)
        assertEquals(listOf("null 1", "again", "old way"), first.sections.map { it.title })
        assertEquals("two sections never share an id", listOf("new", "new#2", "playlists:old way"), first.sections.map { it.id })
        assertEquals("a section without an id of its own has no page to open", listOf(true, false, false), first.sections.map { it.more })
        val next = catalog.explore(ID, "r", 3)
        assertEquals("r 3", next.sections.first().title)
        assertTrue(first.hasMore && !next.hasMore)
        val section = ModExploreSection.of(first.sections.first().link())!!
        assertEquals(first.sections.first().copy(items = ModItems(), more = false), section)
        assertEquals("new", catalog.exploreMore(ID, section.id, section.type, 2).items.albums.single().title)
        assertNull(ModExploreSection.of(JsonObject(mapOf("id" to JsonPrimitive("x")))))
    }

    /** 系统恢复一个开着的歌单时，安装列表还没读出来 */
    @Test
    fun aListAskedForTooEarlyWaitsForTheMods() = runBlocking {
        val mod = install("explore: async () => [{ title: 'New', items: [{ id: 1, title: 'P' }] }],")
        harness.waitFor("the index on disk") { folder.root.resolve("index.json").run { exists() && mod.sha256 in readText() } }
        val restarted = harness.create(load = false)
        val answer = async(start = CoroutineStart.UNDISPATCHED) { ModCatalog(restarted, FakeLxPlatforms()).explore(ID) }
        assertTrue("not refused", answer.isActive)
        restarted.load()
        assertEquals("New", answer.await().sections.single().title)
    }

    @Test
    fun titlesFollowTheLanguageOfTheApp() = runBlocking {
        harness.language = "en"
        val mod = install(
            """
            'name:en': 'Local name',
            explore: async () => [{ title: '新歌', 'title:en': 'New songs', more: true, items: [{ id: 1, title: 'P' }] }],
            home: async () => ({ items: [{ id: 'd', title: '每日', 'title:en': 'Daily', items: [{ id: 1, title: 'P' }] }] }),
            exploreMore: async () => [],
            artist: async () => ({ tabs: ['songs', { id: 'live', title: '现场', 'title:en': 'Live' }] }),
            artistItems: async () => [],
            """
        )
        assertEquals("Local name", mod.contributions.source!!.name)
        assertEquals("New songs", catalog.explore(ID).sections.single().title)
        assertEquals(listOf(null, "Live"), catalog.artist(ModArtist(ID, "1", "N")).tabs.map { it.title })
        assertTrue(harness.log(ID), "has more: true but no id" in harness.log(ID))
    }

    @Test
    fun anArtistPageKeepsWhatWasKnownAndDropsWhatIsNotAllowed() = runBlocking {
        install(
            """
            artist: async (id) => id === 'plain' ? {} : ({
              name: 'Full', coverUrl: 'https://img.example.com/a.jpg', backdropUrl: 'https://evil.example.org/b.jpg', description: 'story',
              facts: ['1', '2', '3', '4', '5', '6', '7', null, ''], followed: true,
              tabs: ['songs', 'nonsense', { id: 'live', title: 'Live', type: 'albums' }, { id: 'songs' }, { id: 'mv' }],
            }),
            artistItems: async (id, tab, page) => [{ id: tab + page, title: id }],
            """
        )
        val plain = catalog.artist(ModArtist(ID, "plain", "Known", detail = "d"))
        assertEquals(ModArtist(ID, "plain", "Known", detail = "d"), plain.artist)
        assertEquals("songs and albums unless the mod says otherwise", listOf("songs", "albums"), plain.tabs.map { it.id })
        val page = catalog.artist(ModArtist(ID, "a", "Known"))
        assertEquals("Full", page.artist.name)
        assertNull(page.backdropUrl)
        assertEquals(6, page.facts.size)
        assertEquals(true, page.followed)
        assertEquals(listOf(ModListKind("songs"), ModListKind("live", "Live", "albums"), ModListKind("mv", null, "songs")), page.tabs)
        assertEquals("a", catalog.artistItems(page.artist, page.tabs[1], 1).items.albums.single().title)
        assertFalse(catalog.artistItems(page.artist, page.tabs[0], 1).hasMore)
    }

    @Test
    fun albumsAndPlaylistsMayFillInTheirOwnHeader() = runBlocking {
        install(
            """
            album: async (id, page) => ({ title: 'Real', date: '2004', artists: [{ id: 'x', name: 'X' }], items: [{ id: 1, title: 'S' }], hasMore: page < 2 }),
            playlist: async (id) => id === 'old' ? [{ id: 1, title: 'S' }] : ({ creator: { name: 'Neri' }, playCount: 12000, saved: true, songCount: 9, items: [] , hasMore: true }),
            """
        )
        val album = catalog.albumSongs(ModAlbum(ID, "1", "Known", songCount = 12), 1)
        assertEquals(ModAlbum(ID, "1", "Real", "X", listOf(ModArtistLink("x", "X")), songCount = 12, date = "2004"), album.album)
        assertTrue(album.hasMore)
        val old = ModPlaylist(ID, "old", "Old")
        assertEquals(old, catalog.playlistSongs(old, 1).playlist)
        val rich = catalog.playlistSongs(ModPlaylist(ID, "new", "New"), 1)
        assertEquals(ModPlaylist(ID, "new", "New", songCount = 9, creator = "Neri", playCount = 12_000, saved = true), rich.playlist)
        assertFalse("an empty page is the last one", rich.hasMore)
        assertEquals("what a link carries is enough to open the page again", "Neri", catalog.playlistOf(ID, rich.playlist!!.link())?.creator)
        assertEquals("Real", catalog.albumOf(ID, album.album!!.link())?.title)
        assertEquals(ModArtist(ID, "x", "X", detail = "d"), catalog.artistOf(ID, ModArtist(ID, "x", "X", detail = "d").link()))
    }

    @Test
    fun aSongCarriesItsArtistsAlbumAndBadges() = runBlocking {
        install(
            """
            search: async () => [
              { id: 1, title: 'A', artists: [{ id: 'x', name: 'X' }, { id: 'y', name: 'Y' }, { name: 'Z' }], album: { id: 9, title: 'T' },
                badges: ['VIP', { text: 'SQ', tone: 'tertiary' }, '', 'a', 'b'], disabled: 'sign in first' },
              { id: 2, title: 'B', artist: 'only text', album: 'plain', disabled: true, badges: 'x' },
              { id: 3, title: 'C', artist: [{ id: 'x', name: 'X' }, 'Y'], albumId: 'k', album: 'K' },
            ],
            """
        )
        val (full, plain, mixed) = catalog.search(ID, "q", 1).songs
        assertEquals("X / Y / Z", full.artist)
        assertEquals("T", full.album)
        assertEquals(
            ModSongInfo(listOf(ModArtistLink("x", "X"), ModArtistLink("y", "Y")), "9", listOf(ModBadge("VIP"), ModBadge("SQ", "tertiary"), ModBadge("a")), "sign in first"),
            full.modInfo
        )
        assertNull("old songs carry nothing extra", plain.modInfo)
        assertEquals("X / Y", mixed.artist)
        assertEquals(ModSongInfo(listOf(ModArtistLink("x", "X")), "k"), mixed.modInfo)
        val told = ModSongs.describe(full)
        assertEquals("the text stays where scripts expect it", "T", (told["album"] as JsonPrimitive).content)
        assertEquals("9", (told["albumId"] as JsonPrimitive).content)
        assertEquals(full, harness.manager.book.find(harness.manager.find(ID)!!, listOf(told)) { emptyList() }.single().copy(modInfo = full.modInfo))
        assertFalse("artists" in ModSongs.describe(plain))
    }

    @Test
    fun morePagesDoNotRepeatWhatIsAlreadyThere() {
        val first = ModItems(albums = listOf(ModAlbum(ID, "1", "A")), artists = listOf(ModArtist(ID, "1", "N")))
        val more = first + ModItems(albums = listOf(ModAlbum(ID, "1", "A"), ModAlbum(ID, "2", "B")), playlists = listOf(ModPlaylist(ID, "1", "P")))
        assertEquals(listOf("album:1", "album:2", "artist:1", "playlist:1"), more.ids)
        assertTrue(ModItems().isEmpty && !more.isEmpty)
    }
}
