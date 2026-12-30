package moe.ouom.neriplayer.core.player.service

import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.media.session.MediaSession
import android.os.Looper
import android.view.KeyEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerEnvironment
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.service.car.CarPlaybackBinder
import moe.ouom.neriplayer.core.player.service.notification.StatusBarLyricNotificationState
import moe.ouom.neriplayer.core.player.service.presentation.AndroidPlaybackServicePresentationPort
import moe.ouom.neriplayer.core.player.service.presentation.PlaybackServiceNotificationRenderInputs
import moe.ouom.neriplayer.core.player.service.presentation.mediaButtonKeyEvent
import moe.ouom.neriplayer.core.player.testing.FakeListenTogetherAccess
import moe.ouom.neriplayer.data.model.settings.lyrics.BluetoothMetadataMode
import moe.ouom.neriplayer.data.settings.SettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = PlaybackPreferenceFailureApplication::class)
class AudioPlayerServiceStartupTest {
    @Test
    fun `creation defers the session artwork and player runtime until a command or binding`() = withFixture {
        create()

        assertDeferredRuntime()
        assertFalse(shadow.isLastForegroundNotificationAttached)
    }

    @Test
    fun `the first playback command enters foreground before initializing its session`() = withFixture {
        observeSessionInitialization {
            assertTrue("foreground must be attached before session initialization", shadow.isLastForegroundNotificationAttached)
            assertNotNull(shadow.lastForegroundNotification)
        }
        create()

        start(1)

        assertNotNull(session())
        assertTrue(shadow.isLastForegroundNotificationAttached)
        assertFalse(service.playerRuntimeReady)
        assertNotNull(service.playerInitializationJob)
    }

    @Test
    fun `the first session metadata leaves restoring the queue to the background job`() = withFixture {
        failPreferencesWith(IllegalStateException("Playback preferences unavailable"))
        create()
        start(1)

        awaitInitialization()

        assertEquals("the main thread must not start its own restore", 0, preferenceReadsOnMainThread)
    }

    @Test
    fun `a wake up key reaches the session before the runtime is ready and is not replayed`() = withFixture {
        val dispatchedKeys = observeMediaButtons()
        create()

        startWithMediaButton(KeyEvent.KEYCODE_HEADSETHOOK, 1)

        assertFalse(service.playerRuntimeReady)
        assertEquals(listOf(KeyEvent.KEYCODE_HEADSETHOOK), dispatchedKeys)
        assertEquals(1, service.pendingStartCommands.size)

        service.drainPendingStartCommands()

        assertEquals(listOf(KeyEvent.KEYCODE_HEADSETHOOK), dispatchedKeys)
    }

    @Test
    fun `car browsing creates a session without starting foreground playback`() = withFixture {
        create()

        val binding = bind()

        assertNotNull(binding.sessionToken)
        assertEquals(session()?.sessionToken, binding.sessionToken)
        assertFalse(binding.runtimeReady.value)
        assertFalse(shadow.isLastForegroundNotificationAttached)
        assertFalse(service.hasReceivedStartCommand)
        assertFalse(AudioPlayerService.isForegroundActiveForDiagnostics())
    }

    @Test
    fun `an unsupported binding does not initialize playback resources`() = withFixture {
        create()

        assertNull(service.onBind(Intent(service, AudioPlayerService::class.java).setAction("unsupported_bind")))

        assertDeferredRuntime()
        assertFalse(shadow.isLastForegroundNotificationAttached)
    }

    @Test
    fun `repeated playback starts and car rebinding retain the original session token`() = withFixture {
        create()
        start(1)
        val token = requireNotNull(session()).sessionToken

        start(2)
        val binding = bind()
        service.onUnbind(carIntent())
        service.onRebind(carIntent())

        assertEquals(token, session()?.sessionToken)
        assertEquals(token, binding.sessionToken)
        assertTrue(shadow.isLastForegroundNotificationAttached)
    }

    @Test
    fun `LAN sync satisfies a new foreground start on an already promoted service`() = withFixture {
        create()
        start(1)
        val token = requireNotNull(session()).sessionToken
        val notification = requireNotNull(shadow.lastForegroundNotification)

        startForegroundSync("lan_listen", 2)

        assertNotSame(notification, shadow.lastForegroundNotification)
        assertTrue(shadow.isLastForegroundNotificationAttached)
        assertEquals(token, session()?.sessionToken)
    }

    @Test
    fun `the full notification follows a temporary one that is not shown yet`() = withFixture {
        create()
        start(1)
        val temporary = shadow.lastForegroundNotification
        delayTemporaryNotification()

        service.presentationPortDelegate.value.publishNotification(renderInputs())

        assertNotSame(temporary, shadow.lastForegroundNotification)
        assertEquals(5, shadow.lastForegroundNotification.actions?.size)
        assertTrue(shadow.isLastForegroundNotificationAttached)
    }

    @Test
    fun `a full notification does not bring a service back to the foreground`() = withFixture {
        create()
        start(1)
        val temporary = shadow.lastForegroundNotification
        delayTemporaryNotification()
        service.isForegroundStarted = false

        service.presentationPortDelegate.value.publishNotification(renderInputs())

        assertSame(temporary, shadow.lastForegroundNotification)
        assertFalse(service.isForegroundStarted)
    }

    @Test
    fun `a browsing session keeps its token when playback starts`() = withFixture {
        create()
        val binding = bind()
        val token = requireNotNull(binding.sessionToken)

        start(1)
        start(2)

        assertEquals(token, session()?.sessionToken)
        assertEquals(token, binding.sessionToken)
        assertTrue(shadow.isLastForegroundNotificationAttached)
    }

    @Test
    fun `safe mode rejects browsing and stops startup without creating playback resources`() = withFixture {
        safeMode = true
        create()
        assertNull(service.onBind(carIntent()))

        start(1)

        assertDeferredRuntime()
        assertTrue(shadow.isStoppedBySelf)
        assertFalse(shadow.isLastForegroundNotificationAttached)
        assertFalse(AudioPlayerService.isForegroundActiveForDiagnostics())
    }

    @Test
    fun `preference initialization failure stops an unbound service and clears pending playback`() = withFixture {
        failPreferencesWith(IllegalStateException("Playback preferences unavailable"))
        create()
        start(1)
        var pendingActionExecuted = false
        service.pendingPlayerActions.addLast { pendingActionExecuted = true }
        assertEquals(1, service.pendingStartCommands.size)
        assertTrue(shadow.isLastForegroundNotificationAttached)

        awaitInitialization()

        assertTrue(shadow.isStoppedBySelf)
        assertFalse(shadow.isLastForegroundNotificationAttached)
        assertFalse(service.allowServiceRestart)
        assertFalse(service.hasReceivedStartCommand)
        assertFalse(AudioPlayerService.isInstanceActiveForDiagnostics())
        assertFalse(AudioPlayerService.isForegroundActiveForDiagnostics())
        assertEquals(0, service.pendingStartCommands.size)
        assertEquals(0, service.pendingPlayerActions.size)
        assertFalse(pendingActionExecuted)
        assertFalse(PlayerManager.initialized)
    }

    @Test
    fun `preference initialization failure keeps a bound session available for a fresh playback start`() = withFixture {
        failPreferencesWith(IllegalStateException("Playback preferences unavailable"))
        create()
        val binding = bind()
        val token = requireNotNull(binding.sessionToken)
        start(1)
        var pendingActionExecuted = false
        service.pendingPlayerActions.addLast { pendingActionExecuted = true }

        val failedInitialization = awaitInitialization()

        assertTrue(shadow.isStoppedBySelf)
        assertFalse(shadow.isLastForegroundNotificationAttached)
        assertFalse(service.allowServiceRestart)
        assertFalse(service.hasReceivedStartCommand)
        assertTrue(AudioPlayerService.isInstanceActiveForDiagnostics())
        assertFalse(binding.runtimeReady.value)
        assertEquals(token, session()?.sessionToken)
        assertEquals(token, binding.sessionToken)
        assertEquals(0, service.pendingStartCommands.size)
        assertEquals(0, service.pendingPlayerActions.size)
        assertFalse(pendingActionExecuted)

        failPreferencesWith(null)
        start(2)

        val retryInitialization = requireNotNull(service.playerInitializationJob)
        assertNotSame(failedInitialization, retryInitialization)
        assertTrue(retryInitialization.isActive)
        assertTrue(shadow.isLastForegroundNotificationAttached)
        assertTrue(service.allowServiceRestart)
        assertTrue(service.hasReceivedStartCommand)
        assertEquals(token, binding.sessionToken)
        assertFalse(binding.runtimeReady.value)
        assertEquals(1, service.pendingStartCommands.size)
    }

    @Test
    fun `cancelled preference initialization does not run foreground failure cleanup`() = withFixture {
        failPreferencesWith(CancellationException("Playback initialization cancelled"))
        create()
        start(1)
        var pendingActionExecuted = false
        service.pendingPlayerActions.addLast { pendingActionExecuted = true }

        val cancelledInitialization = awaitInitialization()

        assertTrue(cancelledInitialization.isCancelled)
        assertFalse(shadow.isStoppedBySelf)
        assertTrue(shadow.isLastForegroundNotificationAttached)
        assertTrue(service.allowServiceRestart)
        assertTrue(service.hasReceivedStartCommand)
        assertTrue(AudioPlayerService.isForegroundActiveForDiagnostics())
        assertEquals(1, service.pendingStartCommands.size)
        assertEquals(1, service.pendingPlayerActions.size)
        assertFalse(pendingActionExecuted)
        assertFalse(PlayerManager.initialized)
    }

    private fun withFixture(block: suspend StartupFixture.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            StartupFixture().use { it.block() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class StartupFixture : AutoCloseable {
        private val application: Application = RuntimeEnvironment.getApplication()
        private val previousEnvironment: PlayerEnvironment?
        private val previousApplication = PlayerManager.engine.applicationForTest
        private val previousInitialized = PlayerManager.initialized
        private val previousInitializationInProgress = PlayerManager.initializationInProgress
        private val previousInstanceActive = AudioPlayerService.isServiceInstanceActive
        private val previousForegroundActive = AudioPlayerService.isServiceForegroundActive
        private val previousActiveInstance = AudioPlayerService.activeServiceInstance
        private val previousSyncStartElapsedRealtime = AudioPlayerService.lastSuccessfulSyncStartElapsedRealtime
        private val previousSyncStartSource = AudioPlayerService.lastSuccessfulSyncStartSource
        private val controller: org.robolectric.android.controller.ServiceController<AudioPlayerService>
        val service: AudioPlayerService
        val shadow get() = shadowOf(service)
        var safeMode = false

        init {
            shadowOf(application).grantPermissions("${application.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
            val presentation = mock(PlayerPresentationHost::class.java)
            doAnswer { safeMode }.`when`(presentation).shouldEnterSafeMode(application)
            val settings = mock(SettingsRepository::class.java)
            `when`(settings.bluetoothMetadataModeFlow).thenReturn(MutableStateFlow(BluetoothMetadataMode.SongAndLyrics))
            val repositories = mock(PlayerRepositoryDependencies::class.java)
            `when`(repositories.settingsRepo).thenReturn(settings)
            previousEnvironment = PlayerDependencies.replaceForTest(null)
            PlayerDependencies.install(PlayerEnvironment(
                application, repositories, mock(PlayerDownloadAccess::class.java), FakeListenTogetherAccess(),
                presentation, { true }, { Job().apply { complete() } },
            ))
            PlayerManager.engine.installForTest(
                application = application,
                initialized = false,
                initializationInProgress = false
            )
            controller = Robolectric.buildService(AudioPlayerService::class.java)
            service = controller.get()
            doAnswer { safeMode }.`when`(presentation).shouldEnterSafeMode(service)
            doAnswer { Intent(Intent.ACTION_MAIN).setPackage(application.packageName) }
                .`when`(presentation).mainActivityIntent(service)
        }

        fun create() { controller.create() }

        fun start(startId: Int) = service.onStartCommand(
            AudioPlayerService.createSyncIntent(service, "startup_test"), 0, startId,
        )

        fun startWithMediaButton(keyCode: Int, startId: Int) = service.onStartCommand(
            Intent(Intent.ACTION_MEDIA_BUTTON)
                .setClass(service, AudioPlayerService::class.java)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode)),
            0, startId,
        )

        fun startForegroundSync(source: String, startId: Int) {
            assertTrue(AudioPlayerService.startSyncService(application, source, forceForeground = true))
            val intent = requireNotNull(shadowOf(application).nextStartedService)
            service.onStartCommand(intent, 0, startId)
        }

        fun carIntent() = Intent(service, AudioPlayerService::class.java).setAction(AudioPlayerService.ACTION_BIND_CAR)

        fun bind() = requireNotNull(service.onBind(carIntent()) as? CarPlaybackBinder)

        val preferenceReadsOnMainThread
            get() = (application as PlaybackPreferenceFailureApplication).preferenceReadsOnMainThread

        fun failPreferencesWith(error: RuntimeException?) {
            (application as PlaybackPreferenceFailureApplication).preferenceFailure = error
        }

        suspend fun awaitInitialization(): Job {
            val job = requireNotNull(service.playerInitializationJob)
            job.join()
            return job
        }

        /** Robolectric 会立即显示前台通知，撤下它来模拟系统还没轮到发布 */
        fun delayTemporaryNotification() {
            assertNull(shadow.lastForegroundNotification.actions)
            application.getSystemService(NotificationManager::class.java).cancelAll()
        }

        fun renderInputs() = PlaybackServiceNotificationRenderInputs(
            song = null, text = "", audioRouteMuted = false, playbackControlPlaying = true,
            favorite = false, interactiveFavorite = false, floatingLyricsEnabled = false,
            lyricState = StatusBarLyricNotificationState(false, null), artwork = null, shareUrl = null,
        )

        fun session(): MediaSession? {
            val port = service.presentationPortDelegate
            return if (port.isInitialized()) port.value.sessionOrNull() else null
        }

        fun observeSessionInitialization(onInitialize: () -> Unit) {
            val port = spy(AndroidPlaybackServicePresentationPort(service))
            val callback = service.mediaSessionCallback
            doAnswer { invocation ->
                onInitialize()
                invocation.callRealMethod()
            }.`when`(port).initializeSession(callback)
            service.presentationPortDelegate = lazy { port }
        }

        fun observeMediaButtons(): List<Int> {
            val keyCodes = mutableListOf<Int>()
            val port = spy(AndroidPlaybackServicePresentationPort(service))
            doAnswer { invocation ->
                mediaButtonKeyEvent(invocation.getArgument(0))?.let { keyCodes += it.keyCode }
                null
            }.`when`(port).dispatchMediaButtonIntent(any())
            service.presentationPortDelegate = lazy { port }
            return keyCodes
        }

        fun assertDeferredRuntime() {
            assertNull(session())
            assertFalse(service.presentationOwnerDelegate.isInitialized())
            assertFalse(service.artworkOwnerDelegate.isInitialized())
            assertFalse(service.playerRuntimeReady)
            assertNull(service.playerInitializationJob)
            assertFalse(PlayerManager.initialized)
        }

        override fun close() {
            service.serviceScope.cancel()
            service.screenInteractiveMonitor.stop()
            session()?.release()
            if (shadow.isLastForegroundNotificationAttached) service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
            AudioPlayerService.isServiceInstanceActive = previousInstanceActive
            AudioPlayerService.isServiceForegroundActive = previousForegroundActive
            AudioPlayerService.activeServiceInstance = previousActiveInstance
            AudioPlayerService.lastSuccessfulSyncStartElapsedRealtime = previousSyncStartElapsedRealtime
            AudioPlayerService.lastSuccessfulSyncStartSource = previousSyncStartSource
            PlayerManager.engine.installForTest(
                initialized = previousInitialized,
                initializationInProgress = previousInitializationInProgress,
                application = previousApplication
            )
            PlayerDependencies.replaceForTest(previousEnvironment)
            failPreferencesWith(null)
        }
    }
}

class PlaybackPreferenceFailureApplication : Application() {
    @Volatile
    var preferenceFailure: RuntimeException? = null
    var preferenceReadsOnMainThread = 0
        private set

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
        if (name == "playback_snapshot_cache") {
            if (Looper.getMainLooper().isCurrentThread) preferenceReadsOnMainThread++
            preferenceFailure?.let { throw it }
        }
        return super.getSharedPreferences(name, mode)
    }
}
