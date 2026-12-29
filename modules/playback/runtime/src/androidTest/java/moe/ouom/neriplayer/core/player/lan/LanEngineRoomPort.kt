package moe.ouom.neriplayer.core.player.lan

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import java.io.File
import java.util.UUID
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.lan.relay.LanRelayOrigin
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanNtpEstimator
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource
import moe.ouom.neriplayer.lanltw.playback.LanScheduledAudioPort
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** 让房间用上真实的播放引擎，接法与 LanPlayerAdapter 相同，不带队列、歌词和前台服务 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LanEngineRoomPort(
    private val context: Context,
    private val takesAudioFocus: Boolean,
    private val file: File? = null,
) : LanPlaybackPort, LanScheduledAudioPort {
    private val song = ListenTogetherTrack("netease:123", "netease", "123", name = "Synthetic test track", artist = "Test", durationMs = 14_000)
    private val ntp = LanNtpEstimator()
    private var engine: LanMedia3AudioEngine? = null
    private var server: LanMediaServer? = null
    private var origin: LanRelayOrigin? = null
    private var resource: LanStreamResource? = null
    private var mediaUrl: HttpUrl? = null
    private var mediaToken = ""
    private var failed: (String) -> Unit = {}
    private var refilled: (String) -> Unit = {}
    val reports = mutableListOf<String>()

    private fun report(code: String) {
        reports += code
        failed(code)
    }

    override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) {
        engine = LanMedia3AudioEngine(context, takesAudioFocus, { _, _, _ -> }, {}, {}, { report("SOURCE") },
            { report("AUDIO_SUSPENDED") }, onRefilled = { refilled(it) }, resumeUnseekableLocally = file != null)
    }

    override fun end() {
        engine?.release()
        engine = null
        origin?.close()
        origin = null
    }

    override fun watchAudioFailure(handler: (String) -> Unit) { failed = handler }
    override fun watchPlaybackRefill(handler: (String) -> Unit) { refilled = handler }
    override fun hostMediaServer(server: LanMediaServer) { this.server = server }
    override fun mediaEndpoint(controlUrl: String, port: Int, token: String) {
        mediaUrl = controlUrl.toHttpUrl().newBuilder().port(port).build()
        mediaToken = token
    }

    override suspend fun prepareSharedSource(track: ListenTogetherTrack, refresh: Boolean): LanPreparedSource {
        origin?.close()
        val opened = withContext(Dispatchers.IO) {
            LanRelayOrigin.open(DefaultDataSource.Factory(context), Uri.fromFile(checkNotNull(file)), "audio/flac")
        }
        origin = opened
        val id = UUID.randomUUID().toString()
        checkNotNull(server).publishStream(id, opened.mime, opened.byteLength, opened.window::open)
        return LanPreparedSource(track, LanStreamResource(id, opened.mime, opened.byteLength))
    }

    override fun sharedStreamResource(track: ListenTogetherTrack, resource: LanStreamResource?) {
        if (this.resource != resource) engine?.invalidate()
        this.resource = resource
    }

    override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double): Boolean {
        val source = resource ?: return false
        val url = checkNotNull(mediaUrl).newBuilder().encodedPath("/media/${source.mediaId}").build()
        return engine?.prepare(source.mediaId, url, mediaToken, source.mimeType, (positionSeconds * 1000).roundToLong()) == true
    }

    override val preparedMediaId: String? get() = engine?.let { audio -> audio.mediaId?.takeIf(audio::ready) }
    override val bufferedUntilSeconds: Double? get() = engine?.bufferedUntilSeconds
    override fun ready(track: ListenTogetherTrack): Boolean = resource?.mediaId?.let { engine?.ready(it) } == true
    override fun currentTrack(): ListenTogetherTrack = song
    override fun positionSeconds(): Double = engine?.positionSeconds ?: 0.0
    override fun isPlaying(): Boolean = engine?.playing == true
    override fun supported(): Boolean = true
    override fun play() { engine?.play() }
    override fun pause() = cancelAudioSchedule()
    override fun seek(positionSeconds: Double) { engine?.seek((positionSeconds * 1000).roundToLong()) }
    override suspend fun setMediaVolume(value: Float) = Unit

    override val outputLatencyMs = 0.0
    override fun audioDiagnostics(): String = engine?.diagnostics() ?: "[]"
    override suspend fun initializeAudio() = Unit
    override suspend fun resetAudioClock() {
        engine?.resetRoomClock()
        ntp.reset()
    }
    override suspend fun receiveProbe(message: LanMessage, receivedAt: Double) = ntp.response(message, receivedAt)
    override fun updateAudioClock(offsetMs: Double, receivedAt: Double) { engine?.updateRoomClock(offsetMs, receivedAt.toLong()) }
    override suspend fun armAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean =
        engine?.arm(message.scheduledAction ?: return false, nudgeMs) == true
    override suspend fun commitAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean =
        engine?.commit(message.scheduledAction ?: return false, message.serverTimeToExecute ?: return false, offsetMs, nudgeMs) == true
    override suspend fun scheduleAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean =
        engine?.schedule(message.scheduledAction ?: return false, message.serverTimeToExecute ?: return false, offsetMs, nudgeMs) == true
    override fun cancelAudioSchedule() { engine?.cancelSchedule() }
    override fun changeAudioNudge(value: Int, delta: Int) { engine?.changeNudge(value) }
}
