package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.engine.imports.ImportCatalog
import moe.ouom.neriplayer.engine.imports.ImportTrack
import moe.ouom.neriplayer.engine.recognition.RecognitionEngine
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.encodeQuery
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.requireSuccess
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.requireNeteaseOk
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_AUDIO_MATCH_URL
import moe.ouom.neriplayer.platform.recognition.RecognitionOutcome
import moe.ouom.neriplayer.platform.recognition.RecognizedSong
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import moe.ouom.neriplayer.platform.recognition.session.RecognitionPlayer
import moe.ouom.neriplayer.platform.recognition.session.RecognitionProblem
import moe.ouom.neriplayer.platform.recognition.session.SOUNDPRINT_BARS
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionPorts
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionSession
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionState
import moe.ouom.neriplayer.platform.recognition.session.SoundprintRing

/** 听到哪一步了。[WAITING] 是麦克风开着、还没有声音，[MATCHING] 是声音够了、在等答复 */
enum class HearingStep { IDLE, WAITING, LISTENING, MATCHING }

enum class HearingTrouble { NO_MATCH, SILENT, BUSY, UNAVAILABLE, MICROPHONE_FAILED, FILE_UNREADABLE, NO_PERMISSION }

enum class HearingCertainty { HIGH, MEDIUM, LOW }

/** 认出来的一首歌。要放、要收藏之前先交给 [SongRecognition.adopt] */
class SongGuess internal constructor(val song: Song, val certainty: HearingCertainty, internal val found: RecognizedSong?) {
    constructor(song: Song, certainty: HearingCertainty) : this(song, certainty, null)
}

data class HearingState(
    val step: HearingStep = HearingStep.IDLE,
    /** 按把握从大到小排好 */
    val songs: List<SongGuess> = emptyList(),
    /** 认出来了，但网易云和 B 站都没有能放的版本。这里是歌名和歌手 */
    val unplayable: String? = null,
    val trouble: HearingTrouble? = null
) {
    val isRunning: Boolean get() = step != HearingStep.IDLE
}

/** 听歌识曲。指纹、什么时候去问、怎么排序和怎么找歌都是安卓那一份，这里只接上录音和播放器 */
class SongRecognition internal constructor(
    private val scope: CoroutineScope,
    netease: NeteaseApi,
    bili: BiliApi,
    private val http: HttpTransport,
    library: LibraryStore,
    private val edits: SongEditStore,
    private val player: PlayerController
) {
    private val engine = RecognitionEngine(PoliteCatalog(PlatformCatalog(netease, bili, library)), ::matchAudio)
    private var device: RecognitionDevice? = null
    private var microphone: DeviceMicrophone? = null
    private val session = SongRecognitionSession(scope, object : SongRecognitionPorts {
        override suspend fun recognize(clip: RecognitionClip): RecognitionOutcome = engine.recognize(clip)
        override suspend fun loadFile(uri: String, maxSeconds: Int): RecognitionClip = checkNotNull(device).clipOf(uri, maxSeconds)
        override val player: RecognitionPlayer = OwnPlayer()
    })

    /** 识曲按钮外面那一圈 */
    val ring: HearingRing = HearingRing(session)

    val current: HearingState get() = session.state.value.toHearing()

    fun attach(device: RecognitionDevice) {
        this.device = device
        microphone = DeviceMicrophone(device)
    }

    fun observe(onChange: (HearingState) -> Unit): Subscription = Subscription(scope.launch { session.state.collect { onChange(it.toHearing()) } })

    /** 正在放歌时先停下来，不然听到的是自己；听完接着放 */
    fun listen() = session.listenToMicrophone(checkNotNull(microphone))

    fun readFile(path: String) = session.readFile(path)

    fun stop() = session.stop()

    /** 页面看不到了，不能再录音；已经在等答复的让它等完 */
    fun stopHearing() = session.stopHearing()

    /** 收起上一次的结果 */
    fun clear() = session.clear()

    fun reportNoPermission() = session.report(RecognitionProblem.PERMISSION_DENIED)

    /** 从 B 站找来的歌，标题是视频的。要用它时才记下正经的歌名、歌手和封面，用户自己改过的不动 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun adopt(heard: SongGuess): Song = guarded {
        val found = heard.found ?: return@guarded heard.song
        val original = engine.payload(found) as? Song ?: return@guarded heard.song
        val named = found.song
        val names = SongEdit(title = named.customName, artist = named.customArtist, coverUrl = named.customCoverUrl)
        if (names.hasInfo && edits.edit(original.key) == null) edits.save(original, names) else edits.decorate(original)
    }

    private fun SongRecognitionState.toHearing() = HearingState(
        step = HearingStep.valueOf(phase.name), songs = songs.map { it.toHeard() },
        unplayable = unplayable?.let { track -> listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" - ") },
        trouble = when (problem) {
            null -> null
            RecognitionProblem.NO_MATCH -> HearingTrouble.NO_MATCH
            RecognitionProblem.SILENT_MICROPHONE, RecognitionProblem.SILENT_SYSTEM -> HearingTrouble.SILENT
            RecognitionProblem.BUSY -> HearingTrouble.BUSY
            RecognitionProblem.UNAVAILABLE -> HearingTrouble.UNAVAILABLE
            RecognitionProblem.CAPTURE_FAILED -> HearingTrouble.MICROPHONE_FAILED
            RecognitionProblem.FILE_UNREADABLE -> HearingTrouble.FILE_UNREADABLE
            RecognitionProblem.PERMISSION_DENIED -> HearingTrouble.NO_PERMISSION
        }
    )

    private fun RecognizedSong.toHeard(): SongGuess {
        val original = engine.payload(this) as? Song ?: song.run {
            Song(
                platform = Platform.NETEASE, id = id.toString(), title = name, artist = artist, album = album, durationMs = durationMs, coverUrl = coverUrl,
                artists = neteaseArtists.orEmpty().map { ArtistRef(it.id.toString(), it.name) }, albumId = albumId.takeIf { it > 0 }?.toString()
            )
        }
        val decorated = edits.decorate(original)
        // 用户自己改过名字的，照用户的显示
        val shown = if (decorated != original) decorated else original.copy(
            title = song.customName ?: original.title, artist = song.customArtist ?: original.artist,
            coverUrl = song.customCoverUrl ?: song.coverUrl ?: original.coverUrl
        )
        return SongGuess(shown, HearingCertainty.valueOf(level.name), this)
    }

    /** 接口不要求登录，这里也不带账号的 Cookie：周围在放什么歌不该和账号连在一起 */
    private suspend fun matchAudio(params: Map<String, String>): String = politely {
        val headers = mapOf(
            "Accept" to "*/*", "Referer" to "https://music.163.com", "User-Agent" to USER_AGENT, "Content-Type" to "application/x-www-form-urlencoded"
        )
        val answer = http.execute(HttpRequest(NETEASE_AUDIO_MATCH_URL, "POST", headers, encodeQuery(params).encodeToByteArray()))
            .requireSuccess("audio match").text()
        parseJsonObject(answer).requireNeteaseOk("audio match")
        answer
    }

    private inner class OwnPlayer : RecognitionPlayer {
        override val shared: Boolean get() = player.isShared
        override val wanted: Boolean get() = player.current.wantsToPlay
        override val sounding: StateFlow<Boolean> get() = player.sounding
        override val standing: Any get() = player.run { listOf(pauses, disturbances, current.song?.key, current.wantsToPlay) }
        override fun pause() = player.pause()

        override fun resume() {
            val before = standing
            scope.launch {
                microphone?.awaitClosed()
                if (!shared && standing == before) player.resume()
            }
        }
    }

    private companion object {
        const val USER_AGENT = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
    }
}

/** 照着它画那一圈。每画一帧先调用 [advance]，再逐格读高低和明暗 */
class HearingRing internal constructor(private val session: SongRecognitionSession) {
    private val ring = SoundprintRing()

    /** 按钮和这一圈之间的声浪有多大，0 到 1 */
    val pulse: Float get() = ring.pulse

    fun advance(seconds: Float) = ring.advance(seconds, session.state.value.phase, session.soundprint.value)

    fun heightAt(bar: Int): Float = ring.heightAt(bar)

    fun lightAt(bar: Int): Float = ring.lightAt(bar)

    companion object {
        const val BARS = SOUNDPRINT_BARS
    }
}

/** 找歌的规则只认安卓那一种限流异常，认出来才不会接着去问 */
private class PoliteCatalog(private val catalog: ImportCatalog) : ImportCatalog by catalog {
    override suspend fun searchNetease(keyword: String): List<ImportTrack> = politely { catalog.searchNetease(keyword) }
}

private const val TOO_OFTEN = 406

private suspend fun <T> politely(block: suspend () -> T): T = try {
    block()
} catch (error: NeriException) {
    throw if (error.kind == ErrorKind.RATE_LIMITED) NeteaseThrottledException(TOO_OFTEN, error.message) else error
}
