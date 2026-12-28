package moe.ouom.neriplayer.ui.screen.local

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.library.buildLocalAlbums
import moe.ouom.neriplayer.data.local.library.buildLocalFolderTree
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import moe.ouom.neriplayer.data.playlist.sort.LocalLibrarySort
import moe.ouom.neriplayer.data.playlist.sort.LocalLibrarySortRepository
import moe.ouom.neriplayer.ui.screen.host.LibrarySelectedItem
import moe.ouom.neriplayer.ui.screen.playlist.insert.createPlaylistInsertPreview
import moe.ouom.neriplayer.ui.screen.playlist.sort.PlaylistSortablePlaybackBar
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LocalSongCollectionSortTest {
    @get:Rule val composeRule = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val repository by lazy {
        val file = temporary.newFile("sort.preferences_pb")
        val store = PreferenceDataStoreFactory.create(scope = storeScope) { file }
        // 先读完一次：界面的协程第一次读到一半时，测试再在同一个线程里等结果就等不到头
        runBlocking { store.data.first() }
        LocalLibrarySortRepository(store)
    }
    private val snackbar = SnackbarHostState()
    private var source by mutableStateOf<LocalSongCollection?>(null)
    private var playlists by mutableStateOf(emptyList<LocalPlaylist>())
    private var sort: LocalCollectionSort? = null
    private lateinit var editor: LocalCollectionOrderEditor

    @After
    fun tearDown() = storeScope.cancel()

    private fun song(path: String, name: String = path.substringAfterLast('/')) = SongItem(
        id = path.hashCode().toLong(), name = name, artist = "Artist", album = "Album", albumId = 0L,
        durationMs = 1_000L, coverUrl = null, mediaUri = path, localFilePath = path, localFileName = path.substringAfterLast('/')
    )

    private val one = song("/m/Rock/1.mp3", name = "Cherry")
    private val two = song("/m/Rock/2.mp3", name = "Apple")
    private val ten = song("/m/Rock/10.mp3", name = "Banana")
    private val live = song("/m/Rock/Live/1.mp3", name = "Aardvark")
    private val rock = listOf(ten, live, two, one)

    private fun folder(songs: List<SongItem>, path: String = "/m/Rock"): LocalSongCollection =
        localFolderCollection(context, path, buildLocalFolderTree(songs) { it.localFilePath?.substringBeforeLast('/') })

    private fun album(songs: List<SongItem>, tags: Map<SongItem, LocalTrackTags>): LocalSongCollection {
        val album = buildLocalAlbums(songs, tags::get, { it.localFilePath?.substringBeforeLast('/') }, "Unknown").single()
        return localAlbumCollection(context, LibrarySelectedItem.LocalAlbum(album.key, null), album)
    }

    private fun show(collection: LocalSongCollection) {
        source = collection
        composeRule.setContent {
            val current = checkNotNull(source)
            editor = rememberLocalCollectionOrderEditor(current.sort?.key, snackbar, repository)
            sort = rememberLocalCollectionSort(current, playlists, editor)
        }
        composeRule.waitForIdle()
    }

    private fun sort() = checkNotNull(sort)
    private fun names() = sort().collection.listedSongs.map { it.name }
    private fun saved(): LocalLibrarySort = runBlocking { repository.sortFlow(sort().profile.key).first() }
    private fun waitFor(condition: () -> Boolean) = composeRule.waitUntil(5_000) { condition() }
    private fun choose(order: LocalPlaylistSortOrder) {
        composeRule.runOnIdle { sort().binding.onOrderChange(order) }
        waitFor { sort().binding.order == order }
    }

    private fun tapUndo() {
        waitFor { snackbar.currentSnackbarData != null }
        composeRule.runOnIdle { checkNotNull(snackbar.currentSnackbarData).performAction() }
    }

    private fun withSearchClock(test: () -> Unit) {
        // 让索引和排名也跟着组合的虚拟时钟走，读完最后一个词条时结果还没交给界面
        val worker = StandardTestDispatcher(composeRule.mainClock.scheduler)
        Mockito.mockStatic(Dispatchers::class.java, Mockito.CALLS_REAL_METHODS).use { dispatchers ->
            dispatchers.`when`<CoroutineDispatcher> { Dispatchers.Default }.thenReturn(worker)
            test()
        }
    }

    @Test
    fun `closed search skips indexing reorders and restored queries follow the latest order`() = withSearchClock {
        val original = List(5_000) { song("/m/Rock/$it.mp3", if (it < 2) "Match" else "Other") }
        var songs by mutableStateOf(original)
        var visible by mutableStateOf(false)
        var query by mutableStateOf("")
        val reads = AtomicInteger()
        var result: List<SongItem>? = null
        composeRule.setContent {
            val matches = rememberLocalCollectionSearchResults(visible, query, songs) {
                reads.incrementAndGet()
                listOf(it.name)
            }
            SideEffect { result = matches }
        }
        repeat(5) {
            composeRule.runOnIdle { songs = songs.reversed() }
            composeRule.runOnIdle {
                assertSame(songs, result)
                assertEquals(0, reads.get())
            }
        }

        composeRule.runOnIdle { visible = true }
        composeRule.runOnIdle { assertEquals(original.size, reads.get()) }
        composeRule.runOnIdle { query = "Match" }
        composeRule.runOnIdle { assertEquals(listOf(original[1], original[0]), result) }
        assertEquals(original.size, reads.get())

        composeRule.runOnIdle { visible = false; query = "" }
        composeRule.runOnIdle {
            assertSame(songs, result)
            visible = true
        }
        composeRule.runOnIdle {
            assertEquals(original.size, reads.get())
            visible = false
        }
        composeRule.runOnIdle {
            songs = original
        }
        composeRule.runOnIdle {
            assertSame(original, result)
            assertEquals(original.size, reads.get())
            query = "Match"
        }
        composeRule.runOnIdle { assertEquals(listOf(original[0], original[1]), result) }
        composeRule.runOnIdle { songs = songs.reversed() }
        composeRule.runOnIdle { assertEquals(listOf(original[1], original[0]), result) }
        assertEquals(3 * original.size, reads.get())
    }

    @Test
    fun `reopening search reuses the index and only a finished query can report no matches`() = withSearchClock {
        var visible by mutableStateOf(true)
        var query by mutableStateOf("Apple")
        val frames = mutableListOf<List<SongItem>?>()
        val reads = AtomicInteger()
        composeRule.setContent {
            val matches = rememberLocalCollectionSearchResults(visible, query, rock) {
                reads.incrementAndGet()
                listOf(it.name)
            }
            SideEffect { frames.add(matches) }
        }
        composeRule.runOnIdle {
            assertNull(frames.first())
            assertFalse(frames.any { it != null && it.isEmpty() })
            assertEquals(listOf(two), frames.last())
            assertEquals(rock.size, reads.get())
            visible = false
            query = ""
        }
        composeRule.runOnIdle {
            assertSame(rock, frames.last())
            frames.clear()
            visible = true
            query = "missing"
        }
        composeRule.runOnIdle {
            assertNull(frames.first())
            assertEquals(emptyList<SongItem>(), frames.last())
            assertEquals(rock.size, reads.get())
            frames.clear()
            query = "Banana"
        }
        composeRule.runOnIdle {
            assertNull(frames.first())
            assertFalse(frames.any { it != null && it.isEmpty() })
            assertEquals(listOf(ten), frames.last())
            assertEquals(rock.size, reads.get())
        }
    }

    @Test
    fun `folder starts in file order and sorts its own songs ahead of the subfolders`() {
        val collection = folder(rock)
        show(collection)
        assertEquals(listOf("Cherry", "Apple", "Banana"), names())
        assertNull(snackbar.currentSnackbarData)

        choose(LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending = false))

        val sorted = sort().collection
        assertEquals(listOf("Apple", "Banana", "Cherry"), names())
        // 播放队列跟着屏幕走，子文件夹的歌仍然排在后面
        assertEquals(listOf(two, ten, one, live), sorted.songs)
        assertEquals(listOf(1, 2, 3), sorted.listedSongs.map { sorted.numberOf(it.stableKey()) })
        // 子文件夹行和分组标题留在歌曲前面
        assertEquals(
            collection.entries.takeWhile { it !is LocalCollectionEntry.Song }.map { it.key },
            sorted.entries.takeWhile { it !is LocalCollectionEntry.Song }.map { it.key }
        )
        assertFalse(sort().canReorder)

        choose(LocalPlaylistSortOrder(LocalPlaylistSortField.FILE_NAME, descending = true))
        assertEquals(listOf("Banana", "Apple", "Cherry"), names())

        // 换回页面默认顺序后不留下设置
        choose(sort().profile.default)
        assertEquals(listOf("Cherry", "Apple", "Banana"), names())
        assertEquals(LocalLibrarySort(), saved())
    }

    @Test
    fun `folder album sort uses the same title for the row hint and playback order`() {
        val imported = one.copy(album = "网易云-Amber")
        val other = two.copy(album = "Blue")
        val manual = ten.copy(album = "Amber")
        show(folder(listOf(imported, other, manual)))

        choose(LocalPlaylistSortOrder(LocalPlaylistSortField.ALBUM, descending = false))

        assertEquals("Amber", sort().binding.albumOf(imported))
        assertEquals(listOf(imported, manual, other), sort().collection.songs)
    }

    @Test
    fun `a folder that only holds subfolders has nothing to sort`() {
        show(folder(listOf(live, song("/m/Rock/Demo/1.mp3")), path = "/m/Rock"))

        assertNull(sort)
    }

    @Test
    fun `multi disc album loses the disc titles once it is sorted differently`() {
        val a = song("/m/A/a.mp3", name = "Zebra")
        val b = song("/m/A/b.mp3", name = "Mango")
        val c = song("/m/A/c.mp3", name = "Apple")
        val tags = mapOf(
            a to LocalTrackTags(trackNumber = 1, discNumber = 1),
            b to LocalTrackTags(trackNumber = 2, discNumber = 1),
            c to LocalTrackTags(trackNumber = 1, discNumber = 2)
        )
        show(album(listOf(c, b, a), tags))
        assertEquals(listOf("Zebra", "Mango", "Apple"), names())
        assertEquals(2, sort().collection.entries.count { it is LocalCollectionEntry.Section })
        // 中间插着碟片标题时不能直接拖
        assertFalse(sort().canReorder)
        assertFalse(LocalPlaylistSortField.ALBUM in sort().profile.fields)

        choose(LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending = false))

        assertEquals(listOf("Apple", "Mango", "Zebra"), names())
        assertTrue(sort().collection.entries.all { it is LocalCollectionEntry.Song })
        assertEquals(1, sort().collection.numberOf(c.stableKey()))
    }

    @Test
    fun `custom order starts from the order the songs had before they moved to folders`() {
        playlists = listOf(LocalPlaylist(id = LocalFilesPlaylist.SYSTEM_ID, name = "Local", songs = mutableListOf(ten, one)))
        show(folder(rock))

        choose(LocalPlaylistSortOrder.Default)

        // 不在旧列表里的歌排在最后
        assertEquals(listOf("Banana", "Cherry", "Apple"), names())
        assertTrue(sort().canReorder)
    }

    @Test
    fun `successive drag targets reuse the source index and keep the folder tail`() {
        val direct = List(5_000) { song("/m/Rock/${it + 1}.mp3") }
        val folder = folder(direct + live)
        var reads = 0
        val queue = object : AbstractList<SongItem>() {
            override val size = folder.songs.size
            override fun get(index: Int): SongItem {
                reads++
                return folder.songs[index]
            }
        }
        val collection = LocalSongCollection(
            key = folder.key, coverKey = folder.coverKey, coverSongs = folder.coverSongs,
            title = folder.title, subtitle = folder.subtitle, metaItems = folder.metaItems,
            songs = queue, entries = folder.entries, searchPlaceholder = "", emptyText = "",
            breadcrumb = folder.breadcrumb, sort = folder.sort
        )
        show(collection)
        val dragged = direct.first().stableKey()
        composeRule.runOnIdle { editor.move(dragged, direct[1].stableKey()) }
        composeRule.waitForIdle()
        val membership = sort().collection.songKeys
        reads = 0
        for (index in listOf(2, 3, 40, 120, 4_999)) {
            composeRule.runOnIdle { editor.move(dragged, direct[index].stableKey()) }
            composeRule.waitForIdle()
            val shown = sort().collection
            assertSame(membership, shown.songKeys)
            assertEquals(direct.first(), shown.listedSongs[index])
            assertEquals(live, shown.songs.last())
            assertEquals(collection.rowOf(direct[index].stableKey()), shown.rowOf(dragged))
        }
        assertEquals(0, reads)
        val shown = sort().collection
        assertEquals(4_999, shown.queueIndexOf(dragged))
        assertEquals(5_000, shown.numberOf(dragged))
        assertEquals(5_000, shown.queueIndexOf(live.stableKey()))
        assertNull(shown.numberOf(live.stableKey()))
        assertFalse(shown.canMove(listOf(live)))
        assertEquals(5_000, (shown.entries.last() as LocalCollectionEntry.Song).number)
    }

    @Test
    @Config(application = PlaylistHostTestApplication::class, qualifiers = "w390dp-h800dp-mdpi")
    fun `showing a dragged order outside search does not read through the playback queue`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val process = app.applicationInfo.processName
        app.applicationInfo.processName = Application.getProcessName()
        try {
            if (!AppContainer.isInitialized()) AppContainer.initialize(app)
            val original = folder(listOf(one, two, ten))
            val moved = original.reordered(listOf(ten, one, two).map { it.stableKey() })
            var tailReads = 0
            val queue = object : AbstractList<SongItem>() {
                override val size = moved.songs.size
                override fun get(index: Int): SongItem {
                    if (index == lastIndex) tailReads++
                    return moved.songs[index]
                }
            }
            val page = LocalSongCollection(
                key = moved.key, coverKey = moved.coverKey, coverSongs = emptyList(),
                title = moved.title, subtitle = "", metaItems = emptyList(),
                songs = queue, entries = moved.entries, searchPlaceholder = "", emptyText = ""
            )
            val navigation = LocalSongCollectionNavigation({}, {}, {}, {}, { _, _ -> })
            tailReads = 0
            composeRule.setContent {
                MaterialTheme {
                    LocalSongCollectionScreen(page, { LocalSongDestinations() }, navigation, offlineMode = true)
                }
            }
            composeRule.onNodeWithText(ten.name).assertExists()
            assertEquals(0, tailReads)
        } finally {
            app.applicationInfo.processName = process
        }
    }

    @Test
    fun `pending order ignores obsolete and repeated keys without losing later songs`() {
        val source = folder(rock)
        val moved = source.reordered(listOf("removed", ten.stableKey(), ten.stableKey(), one.stableKey()))
        assertEquals(listOf(ten, one, two, live), moved.songs)
        assertEquals(listOf(ten, one, two).map { it.stableKey() }, moved.shownKeys())
        assertEquals(3, moved.numberOf(two.stableKey()))
        assertEquals(2, moved.queueIndexOf(two.stableKey()))
        assertEquals(-1, moved.rowOf("removed"))
        assertNull(moved.numberOf("removed"))
        assertNull(moved.queueIndexOf("removed"))
        assertTrue(moved.canMove(listOf(two)))
    }

    @Test
    fun `songs added during a drag follow pending keys before and after saving`() {
        show(folder(rock))
        composeRule.runOnIdle { editor.move(ten.stableKey(), one.stableKey()) }
        composeRule.waitForIdle()
        val added = song("/m/Rock/0.mp3", "New")
        val renamed = one.copy(name = "Renamed")
        composeRule.runOnIdle { source = folder(listOf(added, renamed, renamed, ten, live, two)) }
        composeRule.waitForIdle()
        val pending = listOf(ten, renamed, two, added, live)
        assertEquals(pending, sort().collection.songs)
        assertEquals(LocalLibrarySort(), saved())
        composeRule.runOnIdle { editor.endDrag() }
        waitFor { editor.pendingKeys == null && saved().customKeys == listOf(ten, one, two).map { it.stableKey() } }
        assertEquals(pending, sort().collection.songs)
        tapUndo()
        waitFor { saved() == LocalLibrarySort() }
        composeRule.waitForIdle()
        assertEquals(listOf(added, renamed, two, ten, live), sort().collection.songs)
    }

    @Test
    fun `reading back a saved drag publishes just one custom page`() {
        val original = folder(rock)
        val store = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                transform(data.value).also { data.value = it }
        }
        val sortRepository = LocalLibrarySortRepository(store)
        val customPages = mutableSetOf<LocalSongCollection>()
        composeRule.setContent {
            editor = rememberLocalCollectionOrderEditor(original.sort?.key, snackbar, sortRepository)
            val shown = checkNotNull(rememberLocalCollectionSort(original, emptyList(), editor))
            if (shown.binding.order.isCustomOrder) SideEffect { customPages.add(shown.collection) }
        }
        composeRule.runOnIdle {
            editor.move(ten.stableKey(), one.stableKey())
            editor.endDrag()
        }
        composeRule.waitForIdle()
        assertNull(editor.pendingKeys)
        assertEquals(1, customPages.size)
        assertEquals(listOf(ten, one, two, live), customPages.single().songs)
    }

    @Test
    fun `dragging in the default order switches to a custom order that can be undone`() {
        show(folder(rock))
        assertTrue(sort().canReorder)

        composeRule.runOnIdle {
            editor.move(ten.stableKey(), two.stableKey())
            editor.move(ten.stableKey(), one.stableKey())
        }
        // 松手之前只在屏幕上变，不写入
        composeRule.waitForIdle()
        assertEquals(listOf("Banana", "Cherry", "Apple"), names())
        assertEquals(LocalLibrarySort(), saved())

        composeRule.runOnIdle { editor.endDrag() }
        val keys = listOf(ten, one, two).map { it.stableKey() }
        waitFor { saved() == LocalLibrarySort(LocalPlaylistSortOrder.Default, keys) && editor.pendingKeys == null }
        assertEquals(LocalPlaylistSortOrder.Default, sort().binding.order)

        // 新加进来的歌接在最后，不打乱排好的顺序
        val added = song("/m/Rock/0.mp3", name = "New")
        composeRule.runOnIdle { source = folder(rock + added) }
        composeRule.waitForIdle()
        assertEquals(listOf("Banana", "Cherry", "Apple", "New"), names())

        tapUndo()
        waitFor { saved() == LocalLibrarySort() }
        composeRule.waitForIdle()
        assertEquals(listOf("New", "Cherry", "Apple", "Banana"), names())
    }

    @Test
    fun `dropping a song where it came from changes nothing`() {
        show(folder(rock))

        composeRule.runOnIdle {
            editor.move(ten.stableKey(), two.stableKey())
            editor.move(ten.stableKey(), two.stableKey())
            editor.endDrag()
        }

        composeRule.waitForIdle()
        assertNull(editor.pendingKeys)
        assertEquals(LocalLibrarySort(), saved())
        assertNull(snackbar.currentSnackbarData)
    }

    @Test
    fun `songs cannot be dragged onto folders or while another sort is shown`() {
        val collection = folder(rock)
        show(collection)
        composeRule.runOnIdle {
            assertTrue(editor.canDragOver(one.stableKey()))
            assertFalse(editor.canDragOver(collection.entries.first { it is LocalCollectionEntry.Folder }.key))
            assertFalse(editor.canDragOver(live.stableKey()))
        }

        choose(LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending = false))

        composeRule.runOnIdle {
            assertFalse(editor.canDragOver(one.stableKey()))
            editor.move(one.stableKey(), two.stableKey())
        }
        assertNull(editor.pendingKeys)
    }

    @Test
    fun `saving the shown order keeps it as the custom order`() {
        show(folder(rock))
        val byTitle = LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending = false)
        choose(byTitle)

        composeRule.runOnIdle {
            assertTrue(sort().binding.saveReady)
            sort().binding.onSaveAsCustomOrder()
        }
        waitFor { saved().order == LocalPlaylistSortOrder.Default }
        composeRule.waitForIdle()
        assertEquals(listOf("Apple", "Banana", "Cherry"), names())

        tapUndo()
        waitFor { saved() == LocalLibrarySort(byTitle) }
    }

    @Test
    fun `moving the selection to a position is refused after the list changed`() {
        show(folder(rock))
        val selected = setOf(ten.stableKey())
        val preview = checkNotNull(createPlaylistInsertPreview(sort().collection.listedSongs.map { it.stableKey() }, selected, 1))
        composeRule.runOnIdle { source = folder(rock + song("/m/Rock/0.mp3", name = "New")) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertFalse(editor.insert(preview, selected)) }
        assertEquals(LocalLibrarySort(), saved())

        composeRule.runOnIdle { source = folder(rock) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertTrue(editor.insert(preview, selected)) }
        waitFor { saved().customKeys != null }
        composeRule.waitForIdle()
        assertEquals(listOf("Banana", "Cherry", "Apple"), names())
    }

    @Test
    fun `only songs listed on the page can be moved to a position`() {
        val collection = folder(rock)

        assertTrue(collection.canMove(listOf(one)))
        assertFalse(collection.canMove(emptyList()))
        assertFalse(collection.canMove(listOf(one, live)))
        // 全选时没有别的歌可以作参照
        assertFalse(collection.canMove(listOf(one, two, ten)))
    }

    @Test
    fun `play bar offers sorting and resets to the default of the page`() {
        val default = LocalCollectionSortProfile.folder("/m").default
        var order by mutableStateOf(default)
        var opened = 0
        composeRule.setContent {
            MaterialTheme {
                PlaylistSortablePlaybackBar(
                    order = order, defaultOrder = default, onOpenSheet = { opened++ }, onReset = { order = default },
                    resetDescription = context.getString(AppR.string.local_library_sort_reset)
                ) { action ->
                    assertNotNull(action.contentDescription)
                    assertEquals(order != default, action.active)
                }
            }
        }
        val reset = context.getString(AppR.string.local_library_sort_reset)
        composeRule.onNodeWithContentDescription(reset).assertDoesNotExist()

        composeRule.runOnIdle { order = LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending = false) }
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_sort_field_title), substring = true).performClick()
        assertEquals(1, opened)
        composeRule.onNodeWithContentDescription(reset).performClick()
        composeRule.waitForIdle()

        assertEquals(default, order)
        composeRule.onNodeWithContentDescription(reset).assertDoesNotExist()
    }
}
