package moe.ouom.neriplayer.ui.screen.server.playlist

import android.app.Application
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.platform.subsonic.repository.ServerPlaylistAccess
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicLibraryEditor
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.component.playlist.ServerPlaylistExport
import moe.ouom.neriplayer.ui.component.playlist.ServerPlaylistTargets
import moe.ouom.neriplayer.ui.component.playlist.commonServerProfile
import moe.ouom.neriplayer.ui.screen.server.album.ServerSongRatingContent
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ServerPlaylistEditingTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val profileId = "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791"
    private val playlist = ServerAlbum(profileId, "pl-1", "Commute", "me", null, 2, kind = ServerCollectionKind.PLAYLIST)
    private val editor = mock(SubsonicLibraryEditor::class.java)
    private val messages = mutableListOf<String>()

    private fun text(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun song(id: String, profile: String = profileId) = ServerSongRef(profile, id).let { ref ->
        SongItem(ref.numericId, id, "", "", 0L, 1L, null, mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
    }

    private fun TestScope.actions() = ServerLibraryActions(this, context.resources, editor) { messages += it }

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
            seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false) { Surface { content() } }
    }

    @Test
    fun `adding tells new songs from songs that were already there`() = runTest(UnconfinedTestDispatcher()) {
        doReturn(1, 0).`when`(editor).addToPlaylist(playlist, listOf(song("a")))
        actions().add(playlist, listOf(song("a")))
        actions().add(playlist, listOf(song("a")))
        testScheduler.advanceUntilIdle()
        assertEquals(
            listOf(text(CoreCommonR.string.server_playlist_added, "Commute"),
                text(CoreCommonR.string.server_playlist_already_added, "Commute")),
            messages
        )
    }

    @Test
    fun `whoever hands songs over hears about it only once the server has them`() = runTest(UnconfinedTestDispatcher()) {
        val chosen = listOf(song("a"))
        var done = 0
        doAnswer { throw SubsonicException.protocol(0) }.`when`(editor).addToPlaylist(playlist, chosen)
        doAnswer { throw SubsonicException.protocol(0) }.`when`(editor).createPlaylist(profileId, "New", chosen)
        fun send() {
            actions().add(playlist, chosen) { done++ }
            actions().create(profileId, "New", chosen) { done++ }
            testScheduler.advanceUntilIdle()
        }
        send()
        assertEquals("the songs stay chosen", 0, done)

        doReturn(1).`when`(editor).addToPlaylist(playlist, chosen)
        doReturn(Unit).`when`(editor).createPlaylist(profileId, "New", chosen)
        send()
        assertEquals(2, done)
    }

    @Test
    fun `the title and visibility change only after the server accepted them`() = runTest(UnconfinedTestDispatcher()) {
        val access = ServerPlaylistAccess(editable = true, public = false)
        val state = ServerPlaylistEditState(playlist, { access }, actions()) {}
        doAnswer { throw SubsonicException.protocol(50) }.`when`(editor).renamePlaylist(playlist, "New")
        state.rename("New")
        testScheduler.advanceUntilIdle()
        assertEquals("Commute", state.title)
        assertEquals(listOf(text(CoreCommonR.string.server_error_forbidden)), messages)

        doReturn(Unit).`when`(editor).renamePlaylist(playlist, "New")
        state.rename("New")
        state.togglePublic()
        testScheduler.advanceUntilIdle()
        assertEquals("New", state.title)
        assertTrue(state.isPublic)
    }

    @Test
    fun `the visibility read from the server wins over the last change made here`() = runTest(UnconfinedTestDispatcher()) {
        var access = ServerPlaylistAccess(editable = true, public = false)
        val state = ServerPlaylistEditState(playlist, { access }, actions()) {}
        doReturn(Unit).`when`(editor).setPlaylistPublic(playlist, true)
        state.togglePublic()
        testScheduler.advanceUntilIdle()
        assertTrue(state.isPublic)
        access = access.copy(public = true)
        assertTrue(state.isPublic)
        access = ServerPlaylistAccess(editable = false, public = false)
        assertFalse(state.isPublic)
        // 别的客户端改回了原来的值，也不能再拿出上次在这里设的
        access = ServerPlaylistAccess(editable = true, public = false)
        assertFalse(state.isPublic)
    }

    @Test
    fun `a page that was left is not closed again when its playlist is gone`() = runTest(UnconfinedTestDispatcher()) {
        var closed = 0
        val page = CoroutineScope(coroutineContext + Job())
        val actions = ServerLibraryActions(page, context.resources, editor) { messages += it }
        doAnswer { page.cancel() }.`when`(editor).deletePlaylist(playlist)
        ServerPlaylistEditState(playlist, { null }, actions) { closed++ }.delete()
        testScheduler.advanceUntilIdle()
        assertEquals(0, closed)
    }

    @Test
    fun `the page closes after deleting but stays when deleting fails`() = runTest(UnconfinedTestDispatcher()) {
        var closed = 0
        val state = ServerPlaylistEditState(playlist, { null }, actions()) { closed++ }
        doAnswer { throw SubsonicException.protocol(70) }.`when`(editor).deletePlaylist(playlist)
        state.delete()
        testScheduler.advanceUntilIdle()
        assertEquals(0, closed)
        doReturn(Unit).`when`(editor).deletePlaylist(playlist)
        state.delete()
        testScheduler.advanceUntilIdle()
        assertEquals(1, closed)
    }

    @Test
    fun `a star changes only after it was read and the server accepted it`() = runTest(UnconfinedTestDispatcher()) {
        val album = playlist.copy(kind = ServerCollectionKind.ALBUM)
        var reachable = false
        val star = ServerStarState(
            read = { if (reachable) false else throw SubsonicException.protocol(0) },
            write = { starred, onDone -> actions().star(album, starred, onDone) }
        )
        star.load()
        star.toggle()
        testScheduler.advanceUntilIdle()
        assertNull(star.starred)
        assertEquals(emptyList<String>(), messages)

        reachable = true
        star.load()
        doAnswer { throw SubsonicException.protocol(50) }.`when`(editor).setStarred(album, true)
        star.toggle()
        testScheduler.advanceUntilIdle()
        assertEquals(false, star.starred)
        doReturn(Unit).`when`(editor).setStarred(album, true)
        star.toggle()
        testScheduler.advanceUntilIdle()
        assertEquals(true, star.starred)
        assertEquals(listOf(text(CoreCommonR.string.server_error_forbidden), text(CoreCommonR.string.favorite_added)), messages)
    }

    @Test
    fun `a star takes no further tap until the server has answered`() = runTest(UnconfinedTestDispatcher()) {
        val sent = mutableListOf<Pair<Boolean, (Boolean) -> Unit>>()
        val star = ServerStarState(read = { false }, write = { starred, onResult -> sent += starred to onResult })
        star.load()
        star.toggle()
        star.toggle()
        assertEquals(listOf(true), sent.map { it.first })
        assertFalse(star.canToggle)
        sent.last().second(false)
        assertEquals(false to true, star.starred to star.canToggle)
        star.toggle()
        sent.last().second(true)
        star.toggle()
        assertEquals(listOf(true, true, false), sent.map { it.first })
    }

    @Test
    fun `a star read while it was being changed does not undo the change`() = runTest(UnconfinedTestDispatcher()) {
        val answers = ArrayDeque(listOf(CompletableDeferred(false), CompletableDeferred<Boolean>()))
        val slow = answers.last()
        lateinit var answered: (Boolean) -> Unit
        val star = ServerStarState(read = { answers.removeFirst().await() }, write = { _, onResult -> answered = onResult })
        star.load()
        star.toggle()
        val reading = launch { star.load() }
        answered(true)
        slow.complete(false)
        reading.join()
        assertEquals(true, star.starred)
    }

    @Test
    fun `a star is read again with the page but a tap in between wins`() = runTest(UnconfinedTestDispatcher()) {
        val answers = ArrayDeque(listOf(CompletableDeferred(false), CompletableDeferred(true), CompletableDeferred(true)))
        val star = ServerStarState(read = { answers.removeFirst().await() }, write = { _, onResult -> onResult(true) })
        star.load()
        assertEquals(false, star.starred)
        star.load()
        assertEquals(true, star.starred)

        val late = CompletableDeferred<Boolean>().also { answers[0] = it }
        val loading = launch { star.load() }
        star.toggle()
        late.complete(true)
        loading.join()
        assertEquals(false, star.starred)
    }

    @Test
    fun `albums and playlists of others are not editable`() = runTest {
        fun editable(collection: ServerAlbum, access: ServerPlaylistAccess?) =
            ServerPlaylistEditState(collection, { access }, actions()) {}.editable
        val allowed = ServerPlaylistAccess(editable = true, public = false)
        assertTrue(editable(playlist, allowed))
        assertFalse(editable(playlist, allowed.copy(editable = false)))
        assertFalse(editable(playlist, null))
        assertFalse(editable(playlist.copy(kind = ServerCollectionKind.ALBUM), allowed))
    }

    @Test
    fun `server playlists that arrive after the local ones are shown from the top`() {
        var server by mutableStateOf<ServerPlaylistExport?>(null)
        val local = List(20) { LocalPlaylist(id = it + 1L, name = "Local $it") }
        show {
            PlaylistExportSheet(title = "Add", playlists = local, selectedCount = 1, onDismissRequest = {},
                onCreateAndExport = {}, onExportToPlaylist = {}, server = server)
        }
        rule.onNodeWithText("Local 0").assertIsDisplayed()
        val targets = ServerPlaylistTargets(profileId, "Home", List(3) { playlist.copy(id = "pl-$it", name = "Server $it") })
        rule.runOnIdle { server = ServerPlaylistExport(targets, onCreate = {}, onAdd = {}) }
        rule.onNodeWithText(text(CoreCommonR.string.server_playlist_section, "Home")).assertIsDisplayed()
        rule.onNodeWithText("Server 0").assertIsDisplayed()
    }

    @Test
    fun `server playlists are offered only for songs of one server`() {
        assertEquals(profileId, commonServerProfile(listOf(song("a"), song("b"))))
        assertNull(commonServerProfile(listOf(song("a"), song("b", "0a8a8fc4-1e35-4b5a-884d-8bb2423cc791"))))
        assertNull(commonServerProfile(listOf(song("a"), SongItem(1L, "Local", "", "", 0L, 1L, null))))
        assertNull(commonServerProfile(emptyList()))
    }

    @Test
    fun `a new playlist needs a name and is saved without surrounding spaces`() {
        val names = mutableListOf<String>()
        show { ServerPlaylistNameDialog("", names::add) {} }
        val create = rule.onNodeWithText(text(CoreCommonR.string.action_create))
        create.assertIsNotEnabled()
        rule.onNodeWithTag("serverPlaylistName").performTextReplacement("  Road trip ")
        create.assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(listOf("Road trip"), names) }
        assertFalse(canSavePlaylistName("Commute ", "Commute"))
    }

    @Test
    fun `stars cannot be tapped before the current rating is known`() {
        val rated = mutableListOf<Int>()
        show { ServerSongRatingContent(rating = null, saving = false, error = null) { rated += it } }
        rule.onNodeWithContentDescription(text(CoreCommonR.string.server_rating_value, 3)).assertIsNotEnabled()
    }

    @Test
    fun `tapping a star reports its value`() {
        val rated = mutableListOf<Int>()
        show { ServerSongRatingContent(rating = 2, saving = false, error = null) { rated += it } }
        rule.onNodeWithContentDescription(text(CoreCommonR.string.server_rating_value, 4)).performClick()
        rule.runOnIdle { assertEquals(listOf(4), rated) }
    }
}
