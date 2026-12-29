package moe.ouom.neriplayer.core.player.service.presentation

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.session.MediaSession
import java.time.Duration
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.player.service.notification.StatusBarLyricNotificationState
import moe.ouom.neriplayer.core.player.service.notification.favoriteActionTitle
import moe.ouom.neriplayer.core.player.service.notification.floatingLyricsActionTitle
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AndroidPlaybackNotificationPublicationTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private val ports = mutableListOf<AndroidPlaybackServicePresentationPort>()
    private val presentation = mock(PlayerPresentationHost::class.java)
    private lateinit var port: AndroidPlaybackServicePresentationPort
    private val song = SongItem(1L, "Synthetic title", "Synthetic artist", "Synthetic album", 0L, 30_000L, null)
    private val inputs = PlaybackServiceNotificationRenderInputs(
        song = song, text = song.artist, audioRouteMuted = false, playbackControlPlaying = true,
        favorite = false, interactiveFavorite = false, floatingLyricsEnabled = false,
        lyricState = StatusBarLyricNotificationState(false, null), artwork = null, shareUrl = null
    )

    @Before
    fun setUp() {
        openMainActivityFrom(context)
        PlayerTestEnvironment.install(presentation = presentation)
        notifications.cancelAll()
        port = newPort()
    }

    @After
    fun tearDown() {
        ports.forEach(AndroidPlaybackServicePresentationPort::releaseSessionForDestroy)
        notifications.cancelAll()
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `actual publication tags and confirms the system media notification`() {
        assertNull(port.notificationPublicationToken())

        port.publishNotification(inputs)

        val token = checkNotNull(port.notificationPublicationToken())
        val posted = notifications.activeNotifications.single()
        assertEquals(AudioPlayerService.NOTIFICATION_ID, posted.id)
        assertNull(posted.tag)
        assertEquals(token, publicationToken(posted.notification))
        assertEquals(song.name, posted.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals(song.artist, posted.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertTrue(port.isNotificationPublicationCurrent(token))
    }

    @Test
    fun `foreground builds carry distinct tokens before the notify entry is used`() {
        val first = port.buildNotification(inputs)
        val second = port.buildNotification(inputs)
        val anotherInstance = newPort().buildNotification(inputs)

        assertNotEquals(publicationToken(first), publicationToken(second))
        assertNotEquals(publicationToken(first), publicationToken(anotherInstance))
        assertNull(port.notificationPublicationToken())
        assertFalse(port.isNotificationPublicationCurrent(publicationToken(first)))

        notifications.notify(AudioPlayerService.NOTIFICATION_ID, first)

        assertTrue(port.isNotificationPublicationCurrent(publicationToken(first)))
        assertFalse(port.isNotificationPublicationCurrent(publicationToken(second)))
    }

    @Test
    fun `a later identical publication invalidates the earlier token`() {
        port.publishNotification(inputs)
        val first = checkNotNull(port.notificationPublicationToken())

        port.publishNotification(inputs)

        val latest = checkNotNull(port.notificationPublicationToken())
        assertNotEquals(first, latest)
        assertFalse(port.isNotificationPublicationCurrent(first))
        assertTrue(port.isNotificationPublicationCurrent(latest))
    }

    @Test
    fun `another notification id cannot confirm the media publication token`() {
        val notification = port.buildNotification(inputs)
        notifications.notify(AudioPlayerService.NOTIFICATION_ID + 1, notification)

        assertFalse(port.isNotificationPublicationCurrent(publicationToken(notification)))
    }

    @Test
    fun `a tagged notification cannot confirm the untagged media publication`() {
        val notification = port.buildNotification(inputs)
        notifications.notify("synthetic-other-channel", AudioPlayerService.NOTIFICATION_ID, notification)

        assertFalse(port.isNotificationPublicationCurrent(publicationToken(notification)))
    }

    @Test
    fun `an untagged media notification without the token cannot confirm a publication`() {
        val notification = port.buildNotification(inputs)
        val token = publicationToken(notification)
        notification.extras.remove(PublicationTokenExtra)
        notifications.notify(AudioPlayerService.NOTIFICATION_ID, notification)

        assertFalse(port.isNotificationPublicationCurrent(token))
    }

    @Test
    fun `a temporary notification the system posts late cannot replace the full one`() {
        val systemQueue = ArrayDeque<Notification>()
        port = portWithForegroundQueue(systemQueue)
        systemQueue += port.buildBootstrapNotification()

        port.publishNotification(inputs)
        while (systemQueue.isNotEmpty()) postQueued(systemQueue)

        assertTrue(port.isNotificationPublicationCurrent(checkNotNull(port.notificationPublicationToken())))
        assertEquals(song.name, activeTitle())
    }

    @Test
    fun `updates stay behind the temporary notification until the system has caught up`() {
        val systemQueue = ArrayDeque<Notification>()
        port = portWithForegroundQueue(systemQueue)
        systemQueue += port.buildBootstrapNotification()
        port.publishNotification(inputs)
        postQueued(systemQueue)

        port.publishNotification(inputs.copy(title = "Second"))
        assertEquals("both full notifications wait in the queue", 2, systemQueue.size)
        while (systemQueue.isNotEmpty()) postQueued(systemQueue)
        assertEquals("Second", activeTitle())

        port.publishNotification(inputs.copy(title = "Third"))

        assertTrue("a caught up queue is not used again", systemQueue.isEmpty())
        assertEquals("Third", activeTitle())
    }

    @Test
    fun `a refused foreground update is posted directly`() {
        var attempts = 0
        port = newPort { attempts++; false }
        port.buildBootstrapNotification()

        port.publishNotification(inputs)
        assertEquals(song.name, activeTitle())
        assertTrue(port.isNotificationPublicationCurrent(checkNotNull(port.notificationPublicationToken())))
        port.publishNotification(inputs.copy(title = "Second"))

        assertEquals("a refusal is not repeated", 1, attempts)
        assertEquals("Second", activeTitle())
    }

    @Test
    fun `a foreground update the system drops silently does not block later ones`() {
        var dropped = 0
        port = newPort { dropped++; true }
        port.buildBootstrapNotification()
        port.publishNotification(inputs)
        assertEquals(0, notifications.activeNotifications.size)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        port.publishNotification(inputs)

        assertEquals(1, dropped)
        assertEquals(song.name, activeTitle())
    }

    @Test
    fun `an update is not lost when the system cannot tell what is shown`() {
        val failing = spy(notifications)
        doThrow(IllegalStateException("system query failed")).`when`(failing).activeNotifications
        val brokenContext = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? =
                if (name == NOTIFICATION_SERVICE) failing else super.getSystemService(name)
        }
        openMainActivityFrom(brokenContext)
        val systemQueue = ArrayDeque<Notification>()
        port = newPort(brokenContext) { systemQueue.add(it) }
        port.buildBootstrapNotification()

        port.publishNotification(inputs)

        assertEquals(1, systemQueue.size)
        assertEquals(port.notificationPublicationToken(), publicationToken(systemQueue.single()))
    }

    @Test
    fun `media notification actions follow the media session transport order`() {
        val notification = port.buildNotification(inputs)

        val titles = checkNotNull(notification.actions).map { it.title.toString() }
        assertEquals(
            listOf(
                context.getString(CoreCommonR.string.player_previous),
                context.getString(CoreCommonR.string.player_pause),
                context.getString(CoreCommonR.string.player_next),
                context.getString(favoriteActionTitle(false)),
                context.getString(floatingLyricsActionTitle(false)),
            ),
            titles,
        )
        assertArrayEquals(intArrayOf(0, 1, 2), notification.extras.getIntArray(Notification.EXTRA_COMPACT_ACTIONS))
    }

    private fun openMainActivityFrom(source: Context) {
        doAnswer { Intent(Intent.ACTION_MAIN).setPackage(context.packageName) }
            .`when`(presentation).mainActivityIntent(source)
    }

    private fun newPort(
        portContext: Context = context,
        postForeground: (Notification) -> Boolean = { false },
    ): AndroidPlaybackServicePresentationPort = AndroidPlaybackServicePresentationPort(portContext, postForeground)
        .also { instance ->
            instance.initializeSession(object : MediaSession.Callback() {})
            ports += instance
        }

    /** 与系统相同：startForeground 只把通知放进队列，轮到时才发布 */
    private fun portWithForegroundQueue(queue: ArrayDeque<Notification>) = newPort { queue.add(it) }

    private fun postQueued(queue: ArrayDeque<Notification>) =
        notifications.notify(AudioPlayerService.NOTIFICATION_ID, queue.removeFirst())

    private fun activeTitle(): String? =
        notifications.activeNotifications.single().notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun publicationToken(notification: Notification): String =
        checkNotNull(notification.extras.getString(PublicationTokenExtra))

    private companion object {
        const val PublicationTokenExtra = "moe.ouom.neriplayer.media.publication"
    }
}
