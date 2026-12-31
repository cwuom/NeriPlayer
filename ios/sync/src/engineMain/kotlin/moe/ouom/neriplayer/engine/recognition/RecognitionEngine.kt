package moe.ouom.neriplayer.engine.recognition

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.engine.imports.ImportCatalog
import moe.ouom.neriplayer.engine.imports.PlaylistImporter
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.platform.netease.api.request.neteaseAudioMatchParams
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnricher
import moe.ouom.neriplayer.platform.recognition.RecognitionOutcome
import moe.ouom.neriplayer.platform.recognition.RecognizedSong
import moe.ouom.neriplayer.platform.recognition.SongRecognizer
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import moe.ouom.neriplayer.platform.recognition.netease.NeteaseRecognitionSource
import moe.ouom.neriplayer.platform.recognition.search.SearchRecognizedSongFinder
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi

/**
 * 听歌识曲：指纹、找歌、补全和排序都是安卓那一份。
 *
 * [matchAudio] 把参数发给网易云并返回接口原文。被限流时，它和 [catalog] 的搜索都要抛
 * [moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException]，别的错误换成什么都行
 */
class RecognitionEngine(catalog: ImportCatalog, matchAudio: suspend (params: Map<String, String>) -> String) {
    private val bridge = PlaylistImporter.Bridge(
        catalog, QQMusicSearchApi(TrafficCount.client(TrafficSource.CONTENT).callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS).build())
    )
    private val recognizer = SongRecognizer(
        // 接入新的识别服务时加在这里，安卓那边是 AppContainer 里的同一份名单
        sources = listOf(NeteaseRecognitionSource { fingerprint, seconds -> matchAudio(neteaseAudioMatchParams(fingerprint, seconds)) }),
        finder = SearchRecognizedSongFinder(bridge, PlaylistImportEnricher(bridge))
    )

    suspend fun recognize(clip: RecognitionClip): RecognitionOutcome = withContext(Dispatchers.Default) { recognizer.recognize(clip) }

    /** 搜来的歌还回调用方自己的那个对象；识别服务直接给出来的没有，返回空 */
    fun payload(found: RecognizedSong): Any? = bridge.payload(found.song)

    private companion object {
        const val CALL_TIMEOUT_S = 20L
    }
}
