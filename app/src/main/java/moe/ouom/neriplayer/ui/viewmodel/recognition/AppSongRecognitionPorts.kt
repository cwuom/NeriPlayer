package moe.ouom.neriplayer.ui.viewmodel.recognition

import android.app.Application
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.insight.LocalClipLoader
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportClientSources
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnricher
import moe.ouom.neriplayer.platform.recognition.RecognitionOutcome
import moe.ouom.neriplayer.platform.recognition.SongRecognizer
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import moe.ouom.neriplayer.platform.recognition.netease.NeteaseRecognitionSource
import moe.ouom.neriplayer.platform.recognition.search.SearchRecognizedSongFinder
import moe.ouom.neriplayer.platform.recognition.session.RecognitionPlayer
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionPorts
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi

internal class AppSongRecognitionPorts(application: Application) : SongRecognitionPorts {
    private val clipLoader = LocalClipLoader(application)

    private val recognizer by lazy {
        val search = PlaylistImportClientSources(
            neteaseClient = AppContainer.neteaseClient,
            biliClient = AppContainer.biliClient,
            qqMusicApi = QQMusicSearchApi(AppContainer.sharedOkHttpClient),
            lyricsMatcher = AppContainer.editableLyricsMatcher
        )
        SongRecognizer(
            // 接入新的识别服务只要加在这里，认出的歌会自动去网易云和 B 站找
            sources = listOf(NeteaseRecognitionSource(AppContainer.neteaseClient::matchAudioCancellable)),
            finder = SearchRecognizedSongFinder(search, PlaylistImportEnricher(search))
        )
    }

    override suspend fun recognize(clip: RecognitionClip): RecognitionOutcome = recognizer.recognize(clip)

    override suspend fun loadFile(uri: String, maxSeconds: Int): RecognitionClip =
        clipLoader.load(uri, maxSeconds).let { RecognitionClip(it.samples, it.sampleRate) }

    override val player: RecognitionPlayer = object : RecognitionPlayer {
        override val shared: Boolean
            get() = AppContainer.lanListenTogether.state.value.active ||
                AppContainer.listenTogetherSessionManager.sessionState.value.roomId != null
        override val wanted: Boolean get() = PlayerManager.playbackControlPlayingFlow.value
        override val sounding: StateFlow<Boolean> get() = PlayerManager.playWhenReadyFlow
        override val standing: Any
            get() = Triple(
                PlayerManager.localControlVersion.value,
                PlayerManager.currentAudioDeviceFlow.value,
                // 听的时候把这首从队列里删掉了，就不能接着放起另一首来
                PlayerManager.currentSongFlow.value?.stableKey()
            )

        override fun pause() = PlayerManager.pause()

        override fun resume() = PlayerManager.play()
    }
}
