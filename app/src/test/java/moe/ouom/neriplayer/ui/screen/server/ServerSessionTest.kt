package moe.ouom.neriplayer.ui.screen.server

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.repository.ServerPlayQueue
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ServerSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val profileId = "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791"
    private val session = mock(SubsonicSession::class.java)
    private val messages = mutableListOf<String>()
    private val links = mutableListOf<String>()
    private val played = mutableListOf<ServerPlayQueue>()
    private val commands = MutableSharedFlow<PlaybackCommand>(extraBufferCapacity = 8)
    private var positionMs = 700L
    private val song = ServerSongRef(profileId, "a").let { ref ->
        SongItem(ref.numericId, "A", "", "", 0L, 1L, null, mediaUri = ref.mediaUri, channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)
    }
    private val player = object : ServerSessionPlayer {
        override fun queue() = LocalPlayQueue(listOf(song), 0, positionMs)
        override fun play(queue: ServerPlayQueue) { played += queue }
    }

    private fun TestScope.actions() = ServerSessionActions(this, context.resources, session, player,
        PendingServerPlayback(this, commands), links::add) { messages += it }

    private fun text(id: Int, vararg values: Any) = context.getString(id, *values)

    @Test
    fun `the queue of another device starts playing without a message`() = runTest(UnconfinedTestDispatcher()) {
        val queue = ServerPlayQueue(listOf(song), 0, 9_000L, "Web")
        doReturn(null, queue).`when`(session).playQueue(profileId)
        actions().continueQueue(profileId)
        assertEquals(listOf(text(CoreCommonR.string.server_queue_empty)), messages)
        assertTrue(played.isEmpty())
        actions().continueQueue(profileId)
        assertEquals(listOf(queue), played)
        assertEquals(1, messages.size)
    }

    @Test
    fun `a late queue does not replace what the user has started since`() = runTest(UnconfinedTestDispatcher()) {
        val slow = CompletableDeferred<ServerPlayQueue>()
        val waiting = mock(SubsonicSession::class.java) { invocation ->
            @Suppress("UNCHECKED_CAST")
            if (invocation.method.name != "playQueue") null
            else (suspend { slow.await() }).startCoroutineUninterceptedOrReturn(invocation.arguments.last() as Continuation<ServerPlayQueue>)
        }
        ServerSessionActions(this, context.resources, waiting, player, PendingServerPlayback(this, commands), links::add) { messages += it }
            .continueQueue(profileId)
        commands.emit(PlaybackCommand("PLAY_FROM_QUEUE", PlaybackCommandSource.LOCAL))
        slow.complete(ServerPlayQueue(listOf(song), 0, 0L, "Web"))
        testScheduler.advanceUntilIdle()
        assertTrue(played.isEmpty())
    }

    @Test
    fun `saving keeps the position of the moment the button was pressed`() = runTest {
        doReturn(1).`when`(session).savePlayQueue(profileId, listOf(song), 0, 700L)
        actions().saveQueue(profileId)
        positionMs = 9_000L
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(text(CoreCommonR.string.server_queue_saved, 1)), messages)
    }

    @Test
    fun `saving tells how many songs the server got`() = runTest(UnconfinedTestDispatcher()) {
        doReturn(1, 0).`when`(session).savePlayQueue(profileId, listOf(song), 0, 700L)
        actions().saveQueue(profileId)
        actions().saveQueue(profileId)
        assertEquals(listOf(text(CoreCommonR.string.server_queue_saved, 1), text(CoreCommonR.string.server_queue_nothing)), messages)
    }

    @Test
    fun `a share opens the link and explains when the server does not allow it`() = runTest(UnconfinedTestDispatcher()) {
        doReturn("https://example.test/share/x").`when`(session).share(ServerSongRef(profileId, "a"))
        actions().share(song)
        assertEquals(listOf("https://example.test/share/x"), links)
        assertTrue(messages.isEmpty())
        doAnswer { throw SubsonicException.http(501, null) }.`when`(session).share(ServerSongRef(profileId, "a"))
        actions().share(song)
        assertEquals(listOf(text(CoreCommonR.string.server_share_disabled)), messages)
        actions().share(SongItem(1L, "Local", "", "", 0L, 1L, null))
        assertEquals(1, links.size)
    }

    @Test
    fun `scanning needs an administrator`() = runTest(UnconfinedTestDispatcher()) {
        doReturn(Unit).`when`(session).startScan(profileId)
        actions().scan(profileId)
        doAnswer { throw SubsonicException.protocol(50) }.`when`(session).startScan(profileId)
        actions().scan(profileId)
        assertEquals(listOf(text(CoreCommonR.string.server_scan_started), text(CoreCommonR.string.server_error_forbidden)), messages)
    }
}
