package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.identity.stableKey

import android.app.Application
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongDeleteResult
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalPlaylistDetailViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class LocalPlaylistDetailSelectionPolicyTest {

    @Test
    fun `selecting filtered results only adds displayed songs`() {
        val result = toggleDisplayedSongSelection(
            selectedKeys = emptySet(),
            displayedKeys = setOf("album-a-first", "album-a-second")
        )

        assertEquals(setOf("album-a-first", "album-a-second"), result)
    }

    @Test
    fun `selecting filtered results keeps existing hidden selections`() {
        val result = toggleDisplayedSongSelection(
            selectedKeys = setOf("hidden-song"),
            displayedKeys = setOf("album-a-first", "album-a-second")
        )

        assertEquals(setOf("hidden-song", "album-a-first", "album-a-second"), result)
    }

    @Test
    fun `deselecting filtered results only removes displayed songs`() {
        val result = toggleDisplayedSongSelection(
            selectedKeys = setOf("hidden-song", "album-a-first", "album-a-second"),
            displayedKeys = setOf("album-a-first", "album-a-second")
        )

        assertEquals(setOf("hidden-song"), result)
    }

    @Test
    fun `empty filtered results keep selection unchanged`() {
        val selectedKeys = setOf("hidden-song")

        val result = toggleDisplayedSongSelection(
            selectedKeys = selectedKeys,
            displayedKeys = emptySet()
        )

        assertEquals(selectedKeys, result)
    }

    @Test
    fun `displayed selection state accepts hidden extra selections`() {
        assertTrue(
            areDisplayedSongKeysSelected(
                selectedKeys = setOf("hidden-song", "album-a-first"),
                displayedKeys = setOf("album-a-first")
            )
        )
        assertFalse(
            areDisplayedSongKeysSelected(
                selectedKeys = setOf("hidden-song"),
                displayedKeys = setOf("album-a-first")
            )
        )
    }

    @Test
    fun `batch action keeps every selected song including local sources`() {
        val local = song(id = 1, name = "local").copy(
            mediaUri = "content://media/external/audio/1"
        )
        val remote = song(id = 2, name = "remote")
        val songs = listOf(local, remote, song(id = 3, name = "unselected"))

        val selected = selectedSongsInSourceOrder(
            songs = songs,
            selectedKeys = setOf(local.stableKey(), remote.stableKey())
        )

        assertEquals(listOf(local, remote), selected)
    }

    @Test
    fun `filtering the visible list does not remove hidden selections`() {
        val visible = song(id = 1, name = "visible")
        val hiddenBySearch = song(id = 2, name = "hidden")
        val selectedKeys = setOf(visible.stableKey(), hiddenBySearch.stableKey())

        val retained = retainExistingSongSelectionKeys(
            songs = listOf(visible, hiddenBySearch),
            selectedKeys = selectedKeys
        )

        assertEquals(selectedKeys, retained)
    }

    @Test
    fun `selection cleanup only drops songs removed from the source`() {
        val existing = song(id = 1, name = "existing")
        val removed = song(id = 2, name = "removed")

        val retained = retainExistingSongSelectionKeys(
            songs = listOf(existing),
            selectedKeys = setOf(existing.stableKey(), removed.stableKey())
        )

        assertEquals(setOf(existing.stableKey()), retained)
    }

    @Test
    fun `snapshot display order list survives source mutations`() {
        val source = mutableStateListOf("first", "second", "third")

        val displayOrderSnapshot = snapshotDisplayOrderList(source)
        source.clear()
        source.addAll(listOf("fourth", "fifth"))

        assertEquals(listOf("first", "second", "third"), displayOrderSnapshot)
        assertEquals(listOf("fourth", "fifth"), snapshotDisplayOrderList(source))
    }

    @Test
    fun `exporting selected local songs keeps target display order`() {
        val storedSongs = listOf(
            song(id = 1, name = "newest"),
            song(id = 2, name = "middle"),
            song(id = 3, name = "oldest")
        )
        val selectedKeys = snapshotDisplayOrderList(storedSongs)
            .take(2)
            .mapTo(mutableSetOf()) { it.stableKey() }

        val exportedSongs = selectedSongsInSourceOrder(storedSongs, selectedKeys)

        assertEquals(listOf("newest", "middle"), exportedSongs.map { it.name })
        assertEquals(listOf("newest", "middle"), snapshotDisplayOrderList(exportedSongs).map { it.name })
    }

    @Test
    fun `showing other songs leaves the stored playlist untouched`() {
        val stored = LocalPlaylist(id = -1002L, name = "local", songs = mutableListOf(song(id = 1, name = "imported")))

        val shown = stored.showingSongs(listOf(song(id = 2, name = "downloaded")))

        assertEquals(listOf("downloaded"), shown.songs.map { it.name })
        assertEquals(listOf("imported"), stored.songs.map { it.name })
        assertEquals(stored.id, shown.id)
    }

    private fun song(id: Long, name: String): SongItem {
        return SongItem(
            id = id,
            name = name,
            artist = "artist",
            album = "album",
            albumId = 1L,
            durationMs = 0L,
            coverUrl = null
        )
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class, qualifiers = "w430dp-h920dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalPlaylistDetailSelectionScreenTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var window: View
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val first = SongItem(1L, "Alpha", "Artist", "Album", 1L, 100_000L, null)
    private val second = first.copy(id = 2L, name = "Beta")
    private val playlist = LocalPlaylist(FavoritesPlaylist.SYSTEM_ID, "Favorites", mutableListOf(first, second))
    private val published = MutableStateFlow(listOf(playlist))
    private val deletions = mutableListOf<List<SongItem>>()
    private var failDeletion = false
    private val savedOrders = mutableListOf<List<Long>>()
    private var saveOrder: (List<SongItem>) -> Unit = {}

    @Before
    fun showPlaylist() {
        startTestContainer(application)
        val repository = mock(LocalPlaylistRepository::class.java)
        `when`(repository.playlists).thenReturn(published)
        `when`(repository.initializationReadyFlow).thenReturn(MutableStateFlow(true))
        runTest {
            `when`(repository.awaitInitialized()).thenReturn(true)
            doAnswer { call ->
                val songs = call.getArgument<List<SongItem>>(1)
                deletions.add(songs)
                if (failDeletion) error("write failed")
                songs.mapIndexed { index, song -> LocalPlaylistSongDeleteResult(playlist.id, song, index) }
            }.`when`(repository).removeSongsFromPlaylistByIdentityWithResult(eq(playlist.id), anyList())
            doAnswer { call ->
                val order = call.getArgument<List<SongIdentity>>(1).map { it.id }
                savedOrders.add(order)
                saveOrder(order.map { id -> listOf(first, second).first { it.id == id } })
                true
            }.`when`(repository).reorderSongs(eq(playlist.id), anyList(), isNull())
        }
        val factory = viewModelFactory {
            initializer { LocalPlaylistDetailViewModel(application) { repository } }
        }
        compose.setContent {
            window = LocalView.current.rootView
            viewModel<LocalPlaylistDetailViewModel>(factory = factory)
            MaterialTheme { LocalPlaylistDetailScreen(playlist.id, onBack = {}, offlineMode = true) }
        }
    }

    @Test
    fun `a local playlist of online songs offers completion for all or selected songs`() {
        compose.runOnIdle { PagePictures.save("playlist-local", window) }
        compose.onNodeWithContentDescription(application.getString(AppR.string.song_completion_title)).assertIsEnabled()

        select(first)
        count(1).assertExists()
        compose.onNodeWithContentDescription(application.getString(CoreCommonR.string.cd_more_actions)).performClick()
        compose.onNodeWithText(application.getString(AppR.string.song_completion_choose_title)).assertIsEnabled()
    }

    @Test
    fun `exporting the whole playlist closes a pending creation when the source empties`() {
        compose.onNodeWithContentDescription(application.getString(CoreCommonR.string.playlist_playback_more_options)).performClick()
        compose.onNodeWithText(application.getString(CoreCommonR.string.playlist_export_to_local)).performClick()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("Local export")
        val create = compose.onNodeWithText(application.getString(CoreCommonR.string.playlist_create_and_export))
        create.performClick()
        val confirm = compose.onNodeWithText(application.getString(CoreCommonR.string.playlist_batch_export_confirm_title))
        confirm.assertExists()

        publish()

        confirm.assertDoesNotExist()
        create.assertDoesNotExist()
        publish(first)
        create.assertDoesNotExist()
    }

    @Test
    fun `removing the last selection externally closes confirmation and lowers the tray`() {
        select(first)
        count(1).assertExists()
        deleteButton().assertIsEnabled().performClick()
        confirm(1).assertExists()
        publish(second)

        confirm(1).assertDoesNotExist()
        count(0).assertExists()
        deleteButton().assertDoesNotExist()
        publish(first, second)
        count(0).assertExists()
        assertTrue(deletions.isEmpty())
    }

    @Test
    fun `only the remaining selection is deleted and a failed write restores that song`() {
        select(first)
        compose.onNodeWithText(second.name).performClick()
        count(2).assertExists()
        deleteButton().performClick()
        publish(second)
        failDeletion = true
        confirm(1).performClick()

        compose.onNodeWithText(second.name).assertExists()
        compose.onNodeWithText(first.name).assertDoesNotExist()
        assertEquals(listOf(listOf(second)), deletions)
    }

    @Test
    fun `a new selection survives intermediate snapshots until the deletion is published`() {
        select(first)
        deleteButton().performClick()
        confirm(1).performClick()
        select(second)
        val third = first.copy(id = 3L, name = "Gamma")
        publish(first, third)
        count(1).assertExists()
        publish(second, third)
        count(1).assertExists()
        publish(third)
        count(0).assertExists()
        assertEquals(listOf(listOf(first)), deletions)
    }

    @Test
    fun `search can hide a selection until the song actually leaves the playlist`() {
        compose.onNodeWithContentDescription(application.getString(CoreCommonR.string.cd_search_songs)).performClick()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("Alph")
        compose.mainClock.advanceTimeBy(100)
        awaitRow(first.name)
        compose.onNodeWithText(second.name).assertDoesNotExist()
        select(first)
        val matching = second.copy(name = "Alpha two")
        publish(first.copy(name = "Hidden"), matching)
        awaitRow(matching.name)
        compose.onNodeWithText("Hidden").assertDoesNotExist()
        count(1).assertExists()
        publish(matching)
        count(0).assertExists()
    }

    @Test
    fun `a song synced in during a drag shows up after the drag`() {
        val synced = first.copy(id = 3L, name = "Gamma")
        select(first)
        saveOrder = { order -> published.value = listOf(playlist.copy(songs = (order + synced).toMutableList())) }

        dragFirstBelowSecond { published.value = listOf(playlist.copy(songs = mutableListOf(first, second, synced))) }

        awaitRow(synced.name)
        assertEquals(listOf(listOf(second.id, first.id)), savedOrders)
        val later = first.copy(id = 4L, name = "Delta")
        publish(second, first, synced, later)
        awaitRow(later.name)
    }

    @Test
    fun `a drag that could not be saved goes back and keeps following the playlist`() {
        val synced = first.copy(id = 3L, name = "Gamma")
        select(first)
        saveOrder = { error("write failed") }

        dragFirstBelowSecond {}

        assertEquals(1, savedOrders.size)
        publish(first, second, synced)
        awaitRow(synced.name)
        assertTrue(top(first.name) < top(second.name))
    }

    /** 拖动期间每帧都有动画，时钟要手动走 */
    private fun dragFirstBelowSecond(beforeRelease: () -> Unit) {
        val handles = compose.onAllNodesWithContentDescription(
            application.getString(CoreCommonR.string.common_drag_handle), useUnmergedTree = true
        )
        val from = handles[0].fetchSemanticsNode().boundsInRoot.center
        val rowPitch = handles[1].fetchSemanticsNode().boundsInRoot.center.y - from.y
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(from)
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1f))
        }
        compose.mainClock.advanceTimeBy(200)
        compose.onRoot().performTouchInput { moveBy(Offset(0f, rowPitch + 20f)) }
        compose.mainClock.advanceTimeBy(500)
        beforeRelease()
        compose.mainClock.advanceTimeBy(200)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun top(name: String) = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.top

    private fun publish(vararg songs: SongItem) {
        compose.runOnIdle { published.value = listOf(playlist.copy(songs = songs.toMutableList())) }
        compose.waitForIdle()
    }

    private fun awaitRow(name: String) {
        compose.waitUntil(5_000L) { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun select(song: SongItem) = compose.onNodeWithText(song.name).performTouchInput { longClick() }
    private fun deleteButton() = compose.onNodeWithContentDescription(application.getString(CoreCommonR.string.common_delete_selected))
    private fun confirm(size: Int) = compose.onNodeWithText(application.getString(CoreCommonR.string.local_playlist_delete_count, size))
    private fun count(size: Int) = compose.onNodeWithText(application.resources.getQuantityString(AppR.plurals.common_selected_count, size, size))
}
