package moe.ouom.neriplayer.core.player.testing

import android.app.Application
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerEnvironment
import moe.ouom.neriplayer.core.player.host.PlayerListenTogetherAccess
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.data.model.ltw.room.ListenTogetherRoomState
import moe.ouom.neriplayer.data.model.ltw.session.ListenTogetherSessionState
import moe.ouom.neriplayer.platform.youtube.repository.YouTubeMusicPlaybackRepository
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

internal object PlayerTestEnvironment {
    // PlayerDependencies only ever accepts one Application per process.
    val application: Application = mock(Application::class.java) { call ->
        // getString also comes with arguments for the text, so it is answered by name
        if (call.method.name == "getString") "text" else RETURNS_DEFAULTS.answer(call)
    }.also {
        `when`(it.applicationContext).thenReturn(it)
        // texts shown to the user first ask for the language, and there is no Android to answer in plain tests
        `when`(it.getSharedPreferences(anyString(), anyInt())).thenReturn(mock(SharedPreferences::class.java))
        val resources = englishResources()
        `when`(it.resources).thenReturn(resources)
    }

    fun install(
        listenTogether: PlayerListenTogetherAccess = FakeListenTogetherAccess(),
        repositories: PlayerRepositoryDependencies = repositories(),
        downloads: PlayerDownloadAccess = mock(PlayerDownloadAccess::class.java),
        presentation: PlayerPresentationHost = mock(PlayerPresentationHost::class.java)
    ) {
        PlayerDependencies.install(
            PlayerEnvironment(
                application = application,
                repositories = repositories,
                downloads = downloads,
                listenTogether = listenTogether,
                presentation = presentation,
                isReady = { false },
                launchBackgroundIo = { Job().apply { complete() } }
            )
        )
    }

    fun reset() = install()

    /** PlayerManager keeps the first YouTube repository it asks for, so it must not be missing */
    private fun repositories(): PlayerRepositoryDependencies = mock(PlayerRepositoryDependencies::class.java).also {
        `when`(it.youtubeMusicPlaybackRepository).thenReturn(youtubeRepository)
    }

    private fun englishResources(): Resources {
        val locales = mock(LocaleList::class.java)
        `when`(locales.size()).thenReturn(1)
        `when`(locales[0]).thenReturn(Locale.ENGLISH)
        val configuration = mock(Configuration::class.java)
        `when`(configuration.locales).thenReturn(locales)
        return mock(Resources::class.java).also { `when`(it.configuration).thenReturn(configuration) }
    }

    private val youtubeRepository by lazy { mock(YouTubeMusicPlaybackRepository::class.java) }
}

internal class FakeListenTogetherAccess : PlayerListenTogetherAccess {
    override val roomState = MutableStateFlow<ListenTogetherRoomState?>(null)
    override val sessionState = MutableStateFlow(ListenTogetherSessionState())
    val unavailableAudioLinks = mutableSetOf<Pair<String, String>>()
    var resumeRequests = 0
        private set

    override fun resumeListenerAfterSafetyPause() {
        resumeRequests += 1
    }

    override fun isControllerAudioLinkUnavailable(roomId: String, stableKey: String): Boolean =
        (roomId to stableKey) in unavailableAudioLinks
}
