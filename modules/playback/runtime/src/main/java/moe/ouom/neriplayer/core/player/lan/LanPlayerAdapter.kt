@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import androidx.annotation.VisibleForTesting
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.lan.track.lanStreamSessionSong
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.lan.queue.LanQueueProjection
import moe.ouom.neriplayer.core.player.lan.media.LanCompleteAudioCache
import moe.ouom.neriplayer.core.player.lan.media.LanTransferProgress
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkClient
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkHost
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkStore
import moe.ouom.neriplayer.core.player.lan.artwork.loadLanQueueArtwork
import android.app.Application
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.datasource.cache.Cache
import java.io.File
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.LocalPlaylistPlaybackSource
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.player.timer.SleepTimerManager
import moe.ouom.neriplayer.core.player.url.resolve.ShareableListenTogetherStreamResolution
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.LanSharedPresentation
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSessionSnapshot
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.lanltw.core.LanNtpEstimator
import moe.ouom.neriplayer.lanltw.media.LanMediaDownload
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.media.LanPresentationCodec
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource
import moe.ouom.neriplayer.lanltw.playback.LanScheduledAudioPort
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

internal interface LanPlayerHost {
    val application: Application
    val initialized: Boolean
    val usbExclusivePlaybackEnabled: Boolean
    val allowMixedPlaybackEnabled: Boolean
    val lyriconEnabled: Boolean

    val currentSongFlow: StateFlow<SongItem?>
    val currentQueueFlow: StateFlow<List<SongItem>>
    val currentIndex: Int
    val playbackPositionFlow: StateFlow<Long>
    val playbackDurationFlow: StateFlow<Long>
    val repeatModeFlow: StateFlow<Int>
    val repeatModeSetting: Int
    val shuffleModeFlow: StateFlow<Boolean>
    val currentMediaUrlFlow: StateFlow<String?>
    val currentPlaybackAudioInfoFlow: StateFlow<PlaybackAudioInfo?>
    val mediaUrlResolvedAtMs: Long
    val localPlaylistSource: LocalPlaylistPlaybackSource?

    val localPlayerIsPlaying: Boolean
    val localPlayerState: Int
    val localPlayerSpeed: Float
    fun ensureInitialized()
    fun isPlayerInitialized(): Boolean
    fun pauseLocalPlaybackForRoom()
    fun holdFocusForMixedPlayback(ownSounds: Int, inPlayerOrder: (() -> Unit) -> Unit)
    fun stopLocalPlayback()
    fun clearLocalMediaItems()
    fun stopProgressUpdates()
    fun setTemporaryPlaybackSpeed(speed: Float)
    fun suppressPlaybackForAudioRouteLoss(reason: String)
    fun trackEndSleepTimer(): LanTrackEndSleepTimer

    fun captureQueueSession(): PlayerQueueSessionSnapshot
    fun restoreQueueSession(snapshot: PlayerQueueSessionSnapshot)
    fun updateRepeatModeSetting(repeatMode: Int)
    fun publishRepeatMode(repeatMode: Int)
    fun syncLocalRepeatMode()
    fun setLocalShuffleMode(enabled: Boolean)
    fun bumpCurrentQueueDisplayRevision()
    fun bindLocalPlaylistSource(source: LocalPlaylistPlaybackSource?)
    fun applyRoomPlaybackMode(repeatMode: Int?, shuffleEnabled: Boolean?)
    fun applyRemoteQueueUpdate(songs: List<SongItem>, index: Int)
    fun updateQueuedSong(song: SongItem, transform: (SongItem) -> SongItem?): SongItem?
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true)

    fun clearMediaUrl()
    fun publishAudioInfo(info: PlaybackAudioInfo)
    fun restorePlaybackMedia(url: String?, resolvedAtMs: Long, audioInfo: PlaybackAudioInfo?)
    fun publishRoomPosition(positionMs: Long)
    fun publishRoomPlaying(playing: Boolean)
    fun setPlaybackDuration(durationMs: Long)
    fun publishPlaybackControlPlaying(playing: Boolean)
    fun publishPlayWhenReady(playWhenReady: Boolean)
    fun publishPlayerPlaybackState(state: Int)
    fun syncPlaybackStatsPlayingState(playing: Boolean, reason: String)
    fun reportRoomPlaybackProgress(positionMs: Long)
    fun persistPausedPlaybackState(positionMs: Long)
    fun persistPausedPlaybackState()

    fun updateExternalLyricLine(positionMs: Long)
    fun syncExternalLyrics(song: SongItem?)
    fun syncLyriconSong(song: SongItem?)
    suspend fun loadUnsharedLyrics(song: SongItem): List<LyricEntry>
    suspend fun loadUnsharedTranslatedLyrics(song: SongItem): List<LyricEntry>
    suspend fun loadUnsharedRomanizedLyrics(song: SongItem, original: List<LyricEntry>): List<LyricEntry>

    fun currentShareableStreamUrls(): List<String>
    fun currentPlaybackCacheKeyForRecovery(): String?
    fun lanRelayDataSourceFactory(): ConditionalHttpDataSourceFactory?
    suspend fun awaitPlaybackMediaCache(): Cache?
    fun computeCacheKey(song: SongItem): String
    val currentPlaybackCache: Cache?
    fun isPlaybackCacheKeyUnsafe(key: String): Boolean
    suspend fun readVerifiedCacheForRoom(key: String, song: SongItem): SongUrlResult.Success?
    /** 模组的歌只有主控有，由主控取地址再转发 */
    suspend fun resolveModStream(song: SongItem, forceRefresh: Boolean): SongUrlResult
    suspend fun resolveRoomStreamUrls(
        song: SongItem,
        firstQualityOnly: Boolean = false,
        forceRefresh: Boolean,
        youtubeRecovery: YouTubePlaybackRecoveryStrategy?,
    ): ShareableListenTogetherStreamResolution
    suspend fun resolveNeteaseMatchedLocalSource(song: SongItem): SongUrlResult?
    suspend fun resolveNeteaseAutoBiliSource(song: SongItem): SongUrlResult.Success?
}

internal class LanTrackEndSleepTimer(private val timer: SleepTimerManager) {
    fun shouldStopOnTrackEnd(lastInPlaylist: Boolean): Boolean = timer.shouldStopOnTrackEnd(lastInPlaylist)
    fun cancel() = timer.cancel()
}

class LanPlayerAdapter internal constructor(
    private val playerHost: LanPlayerHost,
    private val hosting: () -> Boolean,
) : LanPlaybackPort, LanScheduledAudioPort {
    constructor(hosting: () -> Boolean) : this(PlayerManagerLanHostPort, hosting)

    private data class Incoming(val track: ListenTogetherTrack, val resource: LanStreamResource,
        val occurrenceId: String?)
    private data class Endpoint(val control: HttpUrl, val port: Int, val token: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mediaVolume by lazy { LanMediaVolume(playerHost.application) }
    private val coverDownloader by lazy { LanMediaDownload(OkHttpClient()) }
    private val guestCover = LanGuestCoverReceiver(scope)
    private val publisher = LanHostStreamPublisher(playerHost)
    private val completeAudio = LanCompleteAudioCache()
    private var queueArtworkClient: LanQueueArtworkClient? = null
    private var queueArtworkHost: LanQueueArtworkHost? = null
    private val presentation = LanAudioPresentation(playerHost = playerHost)
    private var savedSpeed = 1f
    private var originalPlayback: LanGuestPlaybackSnapshot? = null

    /** 模拟 begin() 已记下加入房间前的播放现场，测试不必真的拉起前台服务 */
    @VisibleForTesting
    internal fun rememberOriginalPlaybackForTest(snapshot: LanGuestPlaybackSnapshot) {
        originalPlayback = snapshot
    }

    private var engine: LanMedia3AudioEngine? = null
    private var ntp: LanNtpEstimator? = null
    private var incoming: Incoming? = null
    private var displayedMediaId: String? = null
    private var lastHostSource: Pair<String, SongItem>? = null
    private var endpoint: Endpoint? = null
    private var audioFailure: (String) -> Unit = {}
    private var playbackRefilled: (String) -> Unit = {}
    private data class ArmedIdentity(val revision: Long, val generation: Long, val mediaId: String)
    private var armedIdentity: ArmedIdentity? = null
    override var preparationError: String = "SOURCE"
        private set
    override val completeSourcePreparation: Boolean get() = false
    override fun watchTransferProgress(handler: (Long, Long, () -> Boolean) -> Unit) {
        val progress = LanTransferProgress(android.os.SystemClock::elapsedRealtime, handler)
        publisher.onProgress = { received, total, current -> progress.report(received, total ?: 0, current) }
    }
    override val preparedMediaId: String? get() = engine?.let { audio -> audio.mediaId?.takeIf(audio::ready) }
    override val bufferedUntilSeconds: Double? get() = engine?.bufferedUntilSeconds
    override val outputLatencyMs: Double get() = 0.0
    override val liveNudgeSupported: Boolean get() = engine?.liveNudgeSupported == true

    override fun audioDiagnostics(): String = engine?.diagnostics() ?: "[]"
    override suspend fun initializeAudio() { checkNotNull(engine) }
    override suspend fun resetAudioClock() {
        engine?.resetRoomClock()
        checkNotNull(ntp).reset()
    }
    override suspend fun receiveProbe(message: LanMessage, receivedAt: Double): LanNtpEstimator.Estimate? =
        checkNotNull(ntp).response(message, receivedAt)

    override suspend fun scheduleAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        armedIdentity = null
        preparationError = "SOURCE"
        val action = message.scheduledAction ?: return false
        val source = incoming ?: return false
        val audio = engine ?: return false
        val deadline = message.serverTimeToExecute ?: return false
        if (action.audioSource != source.track.stableKey || audio.mediaId != source.resource.mediaId) return false
        return audio.schedule(action, deadline, offsetMs, nudgeMs)
    }

    override suspend fun armAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        armedIdentity = null
        val action = message.scheduledAction ?: return false
        val source = incoming ?: return false
        val audio = engine ?: return false
        val revision = message.revision ?: return false
        val generation = message.loadGeneration ?: return false
        if (!offsetMs.isFinite() || generation != revision || action.audioSource != source.track.stableKey ||
            audio.mediaId != source.resource.mediaId || !audio.arm(action, nudgeMs)) return false
        armedIdentity = ArmedIdentity(revision, generation, source.resource.mediaId)
        return true
    }

    override suspend fun commitAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        val armed = armedIdentity ?: return false
        val action = message.scheduledAction ?: return false
        val source = incoming ?: return false
        val audio = engine ?: return false
        val deadline = message.serverTimeToExecute ?: return false
        if (message.revision != armed.revision || message.loadGeneration != armed.generation ||
            source.resource.mediaId != armed.mediaId || action.audioSource != source.track.stableKey) return false
        armedIdentity = null
        return audio.commit(action, deadline, offsetMs, nudgeMs)
    }

    override fun updateAudioClock(offsetMs: Double, receivedAt: Double) {
        engine?.updateRoomClock(offsetMs, receivedAt.toLong())
    }

    override fun cancelAudioSchedule() { armedIdentity = null; engine?.cancelSchedule() }
    override fun changeAudioNudge(value: Int, delta: Int) {
        engine?.changeNudge(value)
    }

    override fun watchAudioFailure(handler: (String) -> Unit) { audioFailure = handler }
    override fun watchHostTrackEnd(handler: (ListenTogetherTrack?, Boolean) -> Unit) { LanPlaybackBinding.hostTrackEnded = handler }
    override fun roomTrackEnded(lastInPlaylist: Boolean) { LanPlaybackBinding.checkEndTimer(lastInPlaylist) }
    override fun muteHostForSleep(muted: Boolean) { engine?.muteForSleep(muted) }
    override fun watchRelayInvalidation(handler: (String, String) -> Unit) { publisher.onInvalidated = handler }
    override fun watchPlaybackRefill(handler: (String) -> Unit) { playbackRefilled = handler }

    private fun main() { check(Looper.myLooper() == Looper.getMainLooper()) }
    override fun currentTrack(): ListenTogetherTrack? {
        val selected = playerHost.currentQueueFlow.value.getOrNull(playerHost.currentIndex)
            ?: return LanPlaybackBinding.track(playerHost.currentSongFlow.value)
        val selectedTrack = LanPlaybackBinding.track(selected) ?: return null
        return LanPlaybackBinding.track(playerHost.currentSongFlow.value)
            ?.takeIf { it.stableKey == selectedTrack.stableKey } ?: selectedTrack
    }
    override fun positionSeconds(): Double {
        val selected = currentTrack() ?: return 0.0
        if (LanPlaybackBinding.track(playerHost.currentSongFlow.value)?.stableKey != selected.stableKey) return 0.0
        val source = incoming
        return if (source?.track?.stableKey == selected.stableKey && source.resource.mediaId == displayedMediaId) {
            engine?.positionSeconds ?: playerHost.playbackPositionFlow.value / 1000.0
        } else playerHost.playbackPositionFlow.value / 1000.0
    }
    override fun isPlaying(): Boolean {
        val selected = currentTrack() ?: return false
        if (LanPlaybackBinding.track(playerHost.currentSongFlow.value)?.stableKey != selected.stableKey) return false
        val audio = engine ?: return playerHost.isPlayerInitialized() && playerHost.localPlayerIsPlaying
        val source = incoming
        return source?.track?.stableKey == selected.stableKey && source.resource.mediaId == displayedMediaId && audio.playing
    }
    override fun supported(): Boolean {
        main()
        playerHost.ensureInitialized()
        return playerHost.initialized && playerHost.isPlayerInitialized() && !playerHost.usbExclusivePlaybackEnabled
    }

    override fun currentQueue(): LanQueueState? {
        main()
        val songs = playerHost.currentQueueFlow.value
        val projection = LanQueueProjection.project(songs, playerHost.currentIndex) ?: return null
        val entries = projection.tracks.mapIndexed { index, track ->
            LanQueueEntry(index.toString(36), track)
        }
        if (projection.excludedCount > 0) NPLogger.i("LAN-Queue", "stage=projection excluded=${projection.excludedCount} tracks=${songs.size}")
        LanPlayerQueueBinding.remember(songs)
        return LanQueueState(entries = entries, currentId = entries.getOrNull(projection.selectedIndex)?.id,
            repeatMode = playerHost.repeatModeFlow.value, shuffleEnabled = playerHost.shuffleModeFlow.value)
    }

    override fun watchQueueCommands(handler: (LanQueueEdit) -> Unit) {
        LanPlayerQueueBinding.onCommand = handler
    }

    override fun queueEditResult(result: LanQueueEditResult) {
        main()
        LanPlayerQueueBinding.refreshVisibleSongs(playerHost.currentQueueFlow.value)
        LanPlayerQueueBinding.queueEditResult(result)
    }

    override fun queueConnectionLost() {
        main()
        LanPlayerQueueBinding.refreshVisibleSongs(playerHost.currentQueueFlow.value)
        LanPlayerQueueBinding.clearPendingMoves()
    }

    override fun sharedQueue(queue: LanQueueState) {
        main()
        val current = LanPlayerQueueBinding.state
        if (current != null && queue.revision <= current.revision) return
        LanPlayerQueueBinding.refreshVisibleSongs(playerHost.currentQueueFlow.value)
        val songs = LanPlayerQueueBinding.accept(queue, hosting(), ::sanitizedSong)
        if (hosting()) queueArtworkHost?.update(queue) else queueArtworkClient?.update(queue)
        playerHost.applyRoomPlaybackMode(queue.repeatMode, queue.shuffleEnabled)
        updateSelectedSong(queue, current, songs)
        playerHost.applyRemoteQueueUpdate(songs, LanPlayerQueueBinding.currentIndex())
        if (songs.isNotEmpty()) return
        engine?.invalidate()
        completeAudio.clear()
        incoming = null
        displayedMediaId = null
        armedIdentity = null
        playerHost.setCurrentSongForPlayback(null)
        playerHost.publishRoomPosition(0)
        playerHost.setPlaybackDuration(0)
        playerHost.publishRoomPlaying(false)
        playerHost.publishPlaybackControlPlaying(false)
        playerHost.publishPlayWhenReady(false)
        clearCover()
        LanSharedPresentationStore.clear()
        presentation.end()
    }

    private fun updateSelectedSong(queue: LanQueueState, previous: LanQueueState?, songs: List<SongItem>) {
        val selected = songs.getOrNull(LanPlayerQueueBinding.currentIndex()) ?: return
        val track = LanPlaybackBinding.track(selected) ?: return
        val occurrenceChanged = previous != null && previous.currentId != queue.currentId
        if (!occurrenceChanged && LanPlaybackBinding.track(playerHost.currentSongFlow.value)?.stableKey == track.stableKey) return
        // 队列确认先于音源准备，旧歌曲的地址和进度不能随新选择落盘
        displayedMediaId = null
        playerHost.clearMediaUrl()
        playerHost.publishAudioInfo(PlaybackAudioInfo(lanAudioSource(track, selected)))
        playerHost.setCurrentSongForPlayback(selected)
        playerHost.publishRoomPosition(0)
        playerHost.setPlaybackDuration(track.durationMs)
        playerHost.publishRoomPlaying(false)
        playerHost.publishPlaybackControlPlaying(false)
        playerHost.publishPlayWhenReady(false)
    }

    override fun hostMediaServer(server: LanMediaServer) {
        publisher.server = server
        queueArtworkHost?.close()
        queueArtworkHost = LanQueueArtworkHost(server) { url, sizePx -> loadLanQueueArtwork(url, sizePx, playerHost) }
    }

    override fun mediaEndpoint(controlUrl: String, port: Int, token: String) {
        val next = Endpoint(controlUrl.toHttpUrl(), port, token)
        if (endpoint != next) {
            guestCover.cancelDownload()
            engine?.invalidate()
            completeAudio.clear()
        }
        endpoint = next
        queueArtworkClient?.setEndpoint(next.control, port, token)
    }

    override fun sharedStreamResource(track: ListenTogetherTrack, resource: LanStreamResource?) {
        main()
        val previous = incoming
        if (previous?.track?.stableKey != track.stableKey ||
            previous.resource.copy(presentation = null) != resource?.copy(presentation = null)) {
            LanSharedPresentationStore.clear()
            clearCover()
            engine?.invalidate()
            completeAudio.clear()
        }
        incoming = resource?.let { Incoming(track, it, LanPlayerQueueBinding.state?.currentId) }
    }

    override suspend fun prepareSharedSource(track: ListenTogetherTrack, refresh: Boolean): LanPreparedSource {
        val offers = LanPlaybackBinding.queueOffers
        val selection = offers.forTrack(track)
        val song = selection?.song ?: hostSong(track)
        lastHostSource = track.stableKey to song
        val source = try {
            publisher.offer(track, song, refresh)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (selection != null) offers.discard(selection)
            throw error
        }
        if (selection != null) offers.published(selection, source.streamResource.mediaId)
        return source
    }

    override fun sharedPresentationUpdates(track: ListenTogetherTrack, mediaId: String): Flow<LanSharedPresentation> =
        publisher.presentationUpdates(track, mediaId, lastHostSource?.takeIf { it.first == track.stableKey }?.second ?: hostSong(track))

    private fun hostSong(track: ListenTogetherTrack): SongItem =
        LanPlayerQueueBinding.source(track)
            ?: matchingSong(playerHost.currentQueueFlow.value, track)
            ?: lastHostSource?.takeIf { it.first == track.stableKey }?.second
            ?: sanitizedSong(track)

    private fun matchingSong(songs: List<SongItem>?, track: ListenTogetherTrack): SongItem? =
        songs?.firstOrNull { LanPlaybackBinding.track(it)?.stableKey == track.stableKey }

    override fun sharedPresentation(track: ListenTogetherTrack, presentation: LanSharedPresentation?) {
        if (presentation == null || incoming?.track?.stableKey != track.stableKey) return
        val previous = LanSharedPresentationStore.state.value?.takeIf { it.trackKey == track.stableKey }?.presentation
        LanSharedPresentationStore.publish(track.stableKey, presentation)
        val song = playerHost.currentSongFlow.value ?: return
        if (LanPlaybackBinding.track(song)?.stableKey == track.stableKey) {
            if (previous?.copy(cover = presentation.cover) != presentation) applyPresentation(song, presentation)
            else applyGuestCover(song, presentation)
        }
    }

    override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double): Boolean {
        main()
        preparationError = "SOURCE"
        val audio = engine ?: return false
        val source = incoming?.takeIf { it.track.stableKey == track.stableKey } ?: return prepareRejected(track, "no shared source for this track")
        val mediaEndpoint = endpoint ?: return prepareRejected(track, "media endpoint unknown")
        if (!matchesPreparedOccurrence(track, source.occurrenceId)) {
            preparationError = "SOURCE_CHANGED"
            return prepareRejected(track, "queue moved on before prepare")
        }
        if (playerHost.usbExclusivePlaybackEnabled) { preparationError = "OUTPUT"; return prepareRejected(track, "usb exclusive output is on") }
        val positionMs = (positionSeconds * 1000).roundToLong().coerceAtLeast(0)
        val mediaId = source.resource.mediaId
        val prepared = try {
            val file = if (hosting() && source.resource.completeFile() != null) {
                completeAudio.borrow(source.resource) { publisher.server?.borrowCompleteAudio(mediaId) }
            } else null
            if (file != null) {
                incoming == source && endpoint == mediaEndpoint &&
                    audio.prepareFile(mediaId, file, source.resource.mimeType, positionMs)
            } else {
                val url = mediaEndpoint.control.newBuilder().scheme("http").port(mediaEndpoint.port)
                    .username("").password("").encodedPath("/media/$mediaId").query(null).fragment(null).build()
                audio.prepare(mediaId, url, mediaEndpoint.token, source.resource.mimeType, positionMs)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) {
            preparationError = error.message?.takeIf { it in setOf("AUDIO_CONTENT", "LOCAL_STORAGE", "LOCAL_TRANSFER", "MEMORY_LIMIT") } ?: "LOCAL_TRANSFER"
            NPLogger.w("LAN-Player", "stage=prepare failed code=$preparationError channel=${track.channelId} host=${hosting()}", error)
            return false
        }
        val selectionCurrent = matchesPreparedOccurrence(track, source.occurrenceId)
        if (incoming != source || endpoint != mediaEndpoint || !selectionCurrent || !prepared) {
            if (!selectionCurrent) preparationError = "SOURCE_CHANGED"
            LanPlaybackBinding.queueOffers.consume(mediaId)
            return prepareRejected(track, "prepared=$prepared, selectionCurrent=$selectionCurrent, sourceCurrent=${incoming == source}")
        }
        val offered = LanPlaybackBinding.queueOffers.consume(mediaId)
        val selected = offered?.resolve(playerHost.currentQueueFlow.value)
        preparationError = when {
            isLanDefinitePreview(track.channelId, track.durationMs, audio.seekableDurationMs) -> "FULL_AUDIO_REQUIRED"
            positionMs > 0 && !audio.seekable -> "AUDIO_NOT_SEEKABLE"
            offered != null && selected == null -> "SOURCE_CHANGED"
            else -> {
                if (displayedMediaId != mediaId || selected != null) {
                    if (!publishRoomSong(track, positionMs, selected)) {
                        preparationError = "SOURCE_CHANGED"
                        return prepareRejected(track, "room song no longer matches the queue")
                    }
                    displayedMediaId = mediaId
                }
                NPLogger.i("LAN-Player", "stage=prepare ready channel=${track.channelId} positionMs=$positionMs host=${hosting()}")
                return true
            }
        }
        audio.invalidate()
        playerHost.publishPlayerPlaybackState(Player.STATE_IDLE)
        playerHost.setPlaybackDuration(track.durationMs)
        return prepareRejected(track, "audio is not usable in this room")
    }

    private fun prepareRejected(track: ListenTogetherTrack, reason: String): Boolean {
        NPLogger.w("LAN-Player", "stage=prepare rejected code=$preparationError channel=${track.channelId} host=${hosting()} reason=$reason")
        return false
    }

    private fun matchesPreparedOccurrence(track: ListenTogetherTrack, occurrenceId: String?): Boolean {
        val queue = LanPlayerQueueBinding.state ?: return occurrenceId == null
        return queue.currentId == occurrenceId && queue.entries.any {
            it.id == occurrenceId && it.track.stableKey == track.stableKey
        }
    }

    @VisibleForTesting
    internal fun publishRoomSong(track: ListenTogetherTrack, positionMs: Long, selected: LanQueueSelection?): Boolean {
        val existing = playerHost.currentQueueFlow.value
        val queue = LanPlayerQueueBinding.state
        val source = incoming
        val occurrenceId = if (source == null) queue?.currentId else source.occurrenceId
        if (!matchesPreparedOccurrence(track, occurrenceId)) return false
        val sharedIndex = LanPlayerQueueBinding.currentIndex()
        val shared = queue?.let { room -> room.entries.firstOrNull { it.id == room.currentId } }
            ?.takeIf { it.track.stableKey == track.stableKey &&
                LanPlaybackBinding.track(existing.getOrNull(sharedIndex))?.stableKey == track.stableKey }
        if (queue != null && shared == null) return false
        val selection = if (shared != null) LanQueueSelection(existing, sharedIndex, track.stableKey)
            else if (hosting()) selected ?: currentLanQueueSelection(track, existing, playerHost.currentIndex) { hostSong(track) }
            else LanQueueSelection(listOf(sanitizedSong(track)), 0, track.stableKey)
        val song = selection.song
        playerHost.stopLocalPlayback()
        playerHost.clearLocalMediaItems()
        playerHost.clearMediaUrl()
        playerHost.publishAudioInfo(PlaybackAudioInfo(lanAudioSource(track, song)))
        engine?.audioFormat?.let(::updateAudioFormat)
        playerHost.setCurrentSongForPlayback(song)
        playerHost.publishRoomPosition(positionMs)
        playerHost.applyRemoteQueueUpdate(selection.songs, selection.index)
        LanSharedPresentationStore.forSong(song)?.let { applyPresentation(song, it) }
        return true
    }

    private fun sanitizedSong(track: ListenTogetherTrack): SongItem {
        if (track.channelId == "local" || track.channelId == ServerSongRef.CHANNEL) return lanStreamSessionSong(track)
        return with(PlayerListenTogetherSongMapper) {
            track.copy(streamUrl = null, streamUrls = emptyList(), mediaUri = null).toSongItem()
        }
    }

    private fun applyPresentation(song: SongItem, shared: LanSharedPresentation) {
        val updated = if (isTemporary(song)) playerHost.updateQueuedSong(song) { item ->
            item.copy(name = shared.name, artist = shared.artist, album = shared.album,
                userLyricOffsetMs = shared.lyricOffsetMs).takeUnless { it == item }
        } else null
        if (updated != null) playerHost.setCurrentSongForPlayback(updated)
        else {
            playerHost.syncExternalLyrics(song)
            playerHost.syncLyriconSong(song)
        }
        applyGuestCover(updated ?: song, shared)
    }

    private fun isTemporary(song: SongItem): Boolean =
        !hosting() || song.sourceStableKey?.startsWith("lan-session:") == true

    private fun applyGuestCover(song: SongItem, shared: LanSharedPresentation) {
        if (!isTemporary(song)) return
        val cover = shared.cover ?: run { clearCover(); return }
        val source = incoming ?: return
        val mediaEndpoint = endpoint ?: return
        val directory = File(playerHost.application.cacheDir, "lan-presentation")
        guestCover.show(cover, fetch = {
            coverDownloader.fetchResource(mediaEndpoint.control, mediaEndpoint.port, mediaEndpoint.token,
                cover, directory, LanPresentationCodec.MAX_BYTES)
        }) { file ->
            val current = playerHost.currentSongFlow.value ?: return@show false
            if (!isCurrentPresentation(source, current) || endpoint != mediaEndpoint) return@show false
            // 会话封面优先于成员本机保存的同曲图片
            updateSongCover(current, file.absolutePath)
            true
        }
    }

    private fun isCurrentPresentation(source: Incoming, song: SongItem?): Boolean =
        incoming?.resource?.mediaId == source.resource.mediaId && LanPlaybackBinding.track(song)?.stableKey == source.track.stableKey

    private fun clearCover() {
        val file = guestCover.clear() ?: return
        val song = playerHost.currentSongFlow.value ?: return
        if (song.customCoverUrl == file.absolutePath) updateSongCover(song, null)
    }

    private fun updateSongCover(song: SongItem, path: String?) {
        val updated = playerHost.updateQueuedSong(song) { item ->
            LanPlayerQueueBinding.withSharedCover(item, path).takeUnless { it == item }
        }
        if (updated != null) playerHost.setCurrentSongForPlayback(updated, syncLyricon = false)
    }

    private fun updateAudioFormat(format: Format) {
        val source = incoming ?: return
        playerHost.publishAudioInfo(lanStreamingAudioMetadata(source.track.channelId,
            source.resource.qualityKey, format) { playerHost.application.getString(it) }
            .copy(source = lanAudioSource(source.track, playerHost.currentSongFlow.value)))
    }

    override fun ready(track: ListenTogetherTrack): Boolean = incoming?.takeIf { it.track.stableKey == track.stableKey }
        ?.resource?.mediaId?.let { engine?.ready(it) } == true

    override fun play() { engine?.play() }
    override fun pause() { main(); cancelAudioSchedule() }
    override fun seek(positionSeconds: Double) {
        main()
        if (engine?.seek((positionSeconds * 1000).roundToLong()) == false) audioFailure("AUDIO_NOT_SEEKABLE")
    }
    override suspend fun setMediaVolume(value: Float) { main(); mediaVolume.apply(value) }
    override fun mediaVolume(): Float { main(); return mediaVolume.read() }
    override fun watchMediaVolume(changed: (Float) -> Unit) { main(); mediaVolume.start(changed) }

    override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) {
        main()
        check(supported()) { "OUTPUT" }
        check(AudioPlayerService.startSyncService(playerHost.application, "lan_listen", forceForeground = true)) {
            "SERVICE_STOPPED"
        }
        val snapshot = LanGuestPlaybackSnapshot.capture(playerHost)
        originalPlayback = snapshot
        NPLogger.i("LAN-Player", "stage=begin host=${hosting()} positionMs=${snapshot.positionMs} queue=${playerHost.currentQueueFlow.value.size}")
        LanPlayerQueueBinding.onProjectionChanged = { songs, index ->
            main()
            playerHost.applyRemoteQueueUpdate(songs, index)
        }
        if (!hosting()) {
            val artwork = LanQueueArtworkClient(OkHttpClient())
            queueArtworkClient = artwork
            LanQueueArtworkStore.install(artwork)
        }
        if (hosting()) publisher.captureCurrentSource()
        savedSpeed = playerHost.localPlayerSpeed
        playerHost.setTemporaryPlaybackSpeed(1f)
        playerHost.pauseLocalPlaybackForRoom()
        playerHost.stopProgressUpdates()
        if (!hosting()) {
            playerHost.persistPausedPlaybackState(snapshot.positionMs)
            LanPlaybackBinding.guestPlayback = snapshot
            playerHost.bindLocalPlaylistSource(null)
        }
        LanPlaybackBinding.externalAudio = true
        LanPlaybackBinding.interruptAudio = { reason -> audioFailure(reason) }
        engine = LanMedia3AudioEngine(playerHost.application,
            !playerHost.allowMixedPlaybackEnabled,
            presentation::update, ::updateAudioFormat, { LanPlaybackBinding.ended() }, { audioFailure("SOURCE") },
            { audioFailure("AUDIO_SUSPENDED") }, { preparationError = "AUDIO_NOT_SEEKABLE" },
            onRefilled = playbackRefilled, resumeUnseekableLocally = hosting(),
            holdFocus = playerHost::holdFocusForMixedPlayback)
        LanPlaybackBinding.followFocusSetting = { engine?.setHandlesAudioFocus(!playerHost.allowMixedPlaybackEnabled) }
        ntp = LanNtpEstimator()
        LanPlaybackBinding.command = onCommand
        LanPlaybackBinding.stopped = onStop
        LanPlaybackBinding.isHost = hosting
        if (hosting()) AudioPlayerService.publishCurrentLanArtwork()
    }

    override fun step(direction: Int) { main(); LanPlaybackBinding.step(direction, PlaybackCommandSource.LOCAL) }

    override fun end() {
        main()
        val beforeSession = originalPlayback ?: return
        originalPlayback = null
        LanPlayerQueueBinding.refreshVisibleSongs(playerHost.currentQueueFlow.value)
        LanPlayerQueueBinding.clearPendingMoves()
        LanPlayerQueueBinding.onProjectionChanged = null
        queueArtworkClient?.let { artwork -> LanQueueArtworkStore.clear(artwork); artwork.close() }
        queueArtworkClient = null
        queueArtworkHost?.close()
        queueArtworkHost = null
        playerHost.syncPlaybackStatsPlayingState(playing = false, reason = "lan_session_end")
        engine?.release(); engine = null
        ntp?.let { obsolete -> scope.launch { obsolete.close() } }; ntp = null
        endpoint = null; incoming = null
        displayedMediaId = null
        lastHostSource = null
        publisher.clear()
        completeAudio.clear()
        clearCover()
        mediaVolume.stop()
        val song = playerHost.currentSongFlow.value
        val shared = LanSharedPresentationStore.forSong(song) != null
        LanSharedPresentationStore.clear()
        val temporaryHostSong = song?.sourceStableKey?.startsWith("lan-session:") == true
        val restore = LanPlaybackBinding.guestPlayback ?: beforeSession.takeIf { temporaryHostSong }
        NPLogger.i("LAN-Player", "stage=end restoreLocalQueue=${restore != null}")
        restore?.restore(playerHost)
        LanPlaybackBinding.clear()
        LanPlaybackArtwork.update(null, null)
        playerHost.publishRoomPlaying(false)
        playerHost.publishPlaybackControlPlaying(false)
        playerHost.publishPlayWhenReady(false)
        presentation.end()
        if (playerHost.initialized) {
            playerHost.publishPlayerPlaybackState(playerHost.localPlayerState)
            playerHost.setTemporaryPlaybackSpeed(savedSpeed)
            if (shared && song === playerHost.currentSongFlow.value) {
                playerHost.syncExternalLyrics(song)
                playerHost.syncLyriconSong(song)
            }
            playerHost.persistPausedPlaybackState()
        }
    }
}
