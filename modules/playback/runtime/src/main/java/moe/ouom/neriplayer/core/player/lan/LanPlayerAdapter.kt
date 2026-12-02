@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import moe.ouom.neriplayer.core.player.lan.track.lanStreamSessionSong
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.lan.queue.LanQueueProjection
import moe.ouom.neriplayer.core.player.lan.media.LanCompleteAudioCache
import moe.ouom.neriplayer.core.player.lan.media.LanTransferProgress
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkClient
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkHost
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkStore
import moe.ouom.neriplayer.core.player.lan.artwork.loadLanQueueArtwork
import android.os.Looper
import androidx.media3.common.Format
import androidx.media3.common.Player
import java.io.File
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lyrics.syncExternalBluetoothLyrics
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.core.player.persistence.scheduleStatePersist
import moe.ouom.neriplayer.core.player.playback.pauseImpl
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.LanSharedPresentation
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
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
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

class LanPlayerAdapter(private val hosting: () -> Boolean) : LanPlaybackPort, LanScheduledAudioPort {
    private data class Incoming(val track: ListenTogetherTrack, val resource: LanStreamResource,
        val occurrenceId: String?)
    private data class Endpoint(val control: HttpUrl, val port: Int, val token: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mediaVolume by lazy { LanMediaVolume(PlayerManager.application) }
    private val coverDownloader by lazy { LanMediaDownload(OkHttpClient()) }
    private val guestCover = LanGuestCoverReceiver(scope)
    private val publisher = LanHostStreamPublisher()
    private val completeAudio = LanCompleteAudioCache()
    private var queueArtworkClient: LanQueueArtworkClient? = null
    private var queueArtworkHost: LanQueueArtworkHost? = null
    private val presentation = LanAudioPresentation()
    private var savedSpeed = 1f
    private var originalPlayback: LanGuestPlaybackSnapshot? = null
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
        val selected = PlayerManager.currentQueueFlow.value.getOrNull(PlayerManager.currentIndex)
            ?: return LanPlaybackBinding.track(PlayerManager.currentSongFlow.value)
        val selectedTrack = LanPlaybackBinding.track(selected) ?: return null
        return LanPlaybackBinding.track(PlayerManager.currentSongFlow.value)
            ?.takeIf { it.stableKey == selectedTrack.stableKey } ?: selectedTrack
    }
    override fun positionSeconds(): Double {
        val selected = currentTrack() ?: return 0.0
        if (LanPlaybackBinding.track(PlayerManager.currentSongFlow.value)?.stableKey != selected.stableKey) return 0.0
        val source = incoming
        return if (source?.track?.stableKey == selected.stableKey && source.resource.mediaId == displayedMediaId) {
            engine?.positionSeconds ?: PlayerManager.playbackPositionFlow.value / 1000.0
        } else PlayerManager.playbackPositionFlow.value / 1000.0
    }
    override fun isPlaying(): Boolean {
        val selected = currentTrack() ?: return false
        if (LanPlaybackBinding.track(PlayerManager.currentSongFlow.value)?.stableKey != selected.stableKey) return false
        val audio = engine ?: return PlayerManager.isPlayerInitialized() && PlayerManager.player.isPlaying
        val source = incoming
        return source?.track?.stableKey == selected.stableKey && source.resource.mediaId == displayedMediaId && audio.playing
    }
    override fun supported(): Boolean {
        main()
        PlayerManager.ensureInitialized()
        return PlayerManager.initialized && PlayerManager.isPlayerInitialized() && !PlayerManager.usbExclusivePlaybackEnabled
    }

    override fun currentQueue(): LanQueueState? {
        main()
        val songs = PlayerManager.currentQueueFlow.value
        val projection = LanQueueProjection.project(songs, PlayerManager.currentIndex) ?: return null
        val entries = projection.tracks.mapIndexed { index, track ->
            LanQueueEntry(index.toString(36), track)
        }
        if (projection.excludedCount > 0) NPLogger.i("LAN-Queue", "stage=projection excluded=${projection.excludedCount} tracks=${songs.size}")
        LanPlayerQueueBinding.remember(songs)
        return LanQueueState(entries = entries, currentId = entries.getOrNull(projection.selectedIndex)?.id,
            repeatMode = PlayerManager.repeatModeFlow.value, shuffleEnabled = PlayerManager.shuffleModeFlow.value)
    }

    override fun watchQueueCommands(handler: (LanQueueEdit) -> Unit) {
        LanPlayerQueueBinding.onCommand = handler
    }

    override fun queueEditResult(result: LanQueueEditResult) {
        main()
        LanPlayerQueueBinding.refreshVisibleSongs(PlayerManager.currentQueueFlow.value)
        LanPlayerQueueBinding.queueEditResult(result)
    }

    override fun queueConnectionLost() {
        main()
        LanPlayerQueueBinding.refreshVisibleSongs(PlayerManager.currentQueueFlow.value)
        LanPlayerQueueBinding.clearPendingMoves()
    }

    override fun sharedQueue(queue: LanQueueState) {
        main()
        val current = LanPlayerQueueBinding.state
        if (current != null && queue.revision <= current.revision) return
        LanPlayerQueueBinding.refreshVisibleSongs(PlayerManager.currentQueueFlow.value)
        val songs = LanPlayerQueueBinding.accept(queue, hosting(), ::sanitizedSong)
        if (hosting()) queueArtworkHost?.update(queue) else queueArtworkClient?.update(queue)
        PlayerManager.applyListenTogetherPlaybackMode(queue.repeatMode, queue.shuffleEnabled)
        updateSelectedSong(queue, current, songs)
        PlayerManager.applyRemoteQueueUpdate(songs, LanPlayerQueueBinding.currentIndex())
        if (songs.isNotEmpty()) return
        engine?.invalidate()
        completeAudio.clear()
        incoming = null
        displayedMediaId = null
        armedIdentity = null
        PlayerManager.setCurrentSongForPlayback(null)
        PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.LAN, 0)
        PlayerManager.playbackProgressOwner.setDuration(0)
        PlayerManager.playbackStatus.publishPlaying(PlaybackStatusWriter.LAN, false)
        PlayerManager._playbackControlPlayingFlow.value = false
        PlayerManager._playWhenReadyFlow.value = false
        clearCover()
        LanSharedPresentationStore.clear()
        presentation.end()
    }

    private fun updateSelectedSong(queue: LanQueueState, previous: LanQueueState?, songs: List<SongItem>) {
        val selected = songs.getOrNull(LanPlayerQueueBinding.currentIndex()) ?: return
        val track = LanPlaybackBinding.track(selected) ?: return
        val occurrenceChanged = previous != null && previous.currentId != queue.currentId
        if (!occurrenceChanged && LanPlaybackBinding.track(PlayerManager.currentSongFlow.value)?.stableKey == track.stableKey) return
        // 队列确认先于音源准备，旧歌曲的地址和进度不能随新选择落盘
        displayedMediaId = null
        PlayerManager._currentMediaUrl.value = null
        PlayerManager.currentMediaUrlResolvedAtMs = 0
        PlayerManager._currentPlaybackAudioInfo.value = PlaybackAudioInfo(lanAudioSource(track.channelId))
        PlayerManager.setCurrentSongForPlayback(selected)
        PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.LAN, 0)
        PlayerManager.playbackProgressOwner.setDuration(track.durationMs)
        PlayerManager.playbackStatus.publishPlaying(PlaybackStatusWriter.LAN, false)
        PlayerManager._playbackControlPlayingFlow.value = false
        PlayerManager._playWhenReadyFlow.value = false
    }

    override fun hostMediaServer(server: LanMediaServer) {
        publisher.server = server
        queueArtworkHost?.close()
        queueArtworkHost = LanQueueArtworkHost(server, ::loadLanQueueArtwork)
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
            ?: matchingSong(PlayerManager.currentQueueFlow.value, track)
            ?: lastHostSource?.takeIf { it.first == track.stableKey }?.second
            ?: sanitizedSong(track)

    private fun matchingSong(songs: List<SongItem>?, track: ListenTogetherTrack): SongItem? =
        songs?.firstOrNull { LanPlaybackBinding.track(it)?.stableKey == track.stableKey }

    override fun sharedPresentation(track: ListenTogetherTrack, presentation: LanSharedPresentation?) {
        if (presentation == null || incoming?.track?.stableKey != track.stableKey) return
        val previous = LanSharedPresentationStore.state.value?.takeIf { it.trackKey == track.stableKey }?.presentation
        LanSharedPresentationStore.publish(track.stableKey, presentation)
        val song = PlayerManager.currentSongFlow.value ?: return
        if (LanPlaybackBinding.track(song)?.stableKey == track.stableKey) {
            if (previous?.copy(cover = presentation.cover) != presentation) applyPresentation(song, presentation)
            else applyGuestCover(song, presentation)
        }
    }

    override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double): Boolean {
        main()
        preparationError = "SOURCE"
        val audio = engine ?: return false
        val source = incoming?.takeIf { it.track.stableKey == track.stableKey } ?: return false
        val mediaEndpoint = endpoint ?: return false
        if (!matchesPreparedOccurrence(track, source.occurrenceId)) {
            preparationError = "SOURCE_CHANGED"
            return false
        }
        if (PlayerManager.usbExclusivePlaybackEnabled) { preparationError = "OUTPUT"; return false }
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
            return false
        }
        val selectionCurrent = matchesPreparedOccurrence(track, source.occurrenceId)
        if (incoming != source || endpoint != mediaEndpoint || !selectionCurrent || !prepared) {
            if (!selectionCurrent) preparationError = "SOURCE_CHANGED"
            LanPlaybackBinding.queueOffers.consume(mediaId)
            return false
        }
        val offered = LanPlaybackBinding.queueOffers.consume(mediaId)
        val selected = offered?.resolve(PlayerManager.currentQueueFlow.value)
        preparationError = when {
            isLanDefinitePreview(track.channelId, track.durationMs, audio.seekableDurationMs) -> "FULL_AUDIO_REQUIRED"
            positionMs > 0 && !audio.seekable -> "AUDIO_NOT_SEEKABLE"
            offered != null && selected == null -> "SOURCE_CHANGED"
            else -> {
                if (displayedMediaId != mediaId || selected != null) {
                    if (!publishRoomSong(track, positionMs, selected)) {
                        preparationError = "SOURCE_CHANGED"
                        return false
                    }
                    displayedMediaId = mediaId
                }
                return true
            }
        }
        audio.invalidate()
        PlayerManager._playerPlaybackStateFlow.value = Player.STATE_IDLE
        PlayerManager.playbackProgressOwner.setDuration(track.durationMs)
        return false
    }

    private fun matchesPreparedOccurrence(track: ListenTogetherTrack, occurrenceId: String?): Boolean {
        val queue = LanPlayerQueueBinding.state ?: return occurrenceId == null
        return queue.currentId == occurrenceId && queue.entries.any {
            it.id == occurrenceId && it.track.stableKey == track.stableKey
        }
    }

    private fun publishRoomSong(track: ListenTogetherTrack, positionMs: Long, selected: LanQueueSelection?): Boolean {
        val existing = PlayerManager.currentQueueFlow.value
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
            else if (hosting()) selected ?: currentLanQueueSelection(track, existing, PlayerManager.currentIndex) { hostSong(track) }
            else LanQueueSelection(listOf(sanitizedSong(track)), 0, track.stableKey)
        val song = selection.song
        PlayerManager.player.stop()
        PlayerManager.player.clearMediaItems()
        PlayerManager._currentMediaUrl.value = null
        PlayerManager.currentMediaUrlResolvedAtMs = 0
        PlayerManager._currentPlaybackAudioInfo.value = PlaybackAudioInfo(lanAudioSource(track.channelId))
        engine?.audioFormat?.let(::updateAudioFormat)
        PlayerManager.setCurrentSongForPlayback(song)
        PlayerManager.playbackStatus.publishPosition(PlaybackStatusWriter.LAN, positionMs)
        PlayerManager.applyRemoteQueueUpdate(selection.songs, selection.index)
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
        val updated = if (isTemporary(song)) PlayerManager.updateQueuedSong(song) { item ->
            item.copy(name = shared.name, artist = shared.artist, album = shared.album,
                userLyricOffsetMs = shared.lyricOffsetMs).takeUnless { it == item }
        } else null
        if (updated != null) PlayerManager.setCurrentSongForPlayback(updated)
        else {
            PlayerManager.syncExternalBluetoothLyrics(song)
            PlayerManager.syncLyriconSong(song)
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
        val directory = File(PlayerManager.application.cacheDir, "lan-presentation")
        guestCover.show(cover, fetch = {
            coverDownloader.fetchResource(mediaEndpoint.control, mediaEndpoint.port, mediaEndpoint.token,
                cover, directory, LanPresentationCodec.MAX_BYTES)
        }) { file ->
            val current = PlayerManager.currentSongFlow.value ?: return@show false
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
        val song = PlayerManager.currentSongFlow.value ?: return
        if (song.customCoverUrl == file.absolutePath) updateSongCover(song, null)
    }

    private fun updateSongCover(song: SongItem, path: String?) {
        val updated = PlayerManager.updateQueuedSong(song) { item ->
            LanPlayerQueueBinding.withSharedCover(item, path).takeUnless { it == item }
        }
        if (updated != null) PlayerManager.setCurrentSongForPlayback(updated, syncLyricon = false)
    }

    private fun updateAudioFormat(format: Format) {
        val source = incoming ?: return
        PlayerManager._currentPlaybackAudioInfo.value = lanStreamingAudioMetadata(source.track.channelId,
            source.resource.qualityKey, format) { PlayerManager.application.getString(it) }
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
        check(AudioPlayerService.startSyncService(PlayerManager.application, "lan_listen", forceForeground = true)) {
            "SERVICE_STOPPED"
        }
        val snapshot = LanGuestPlaybackSnapshot.capture()
        originalPlayback = snapshot
        LanPlayerQueueBinding.onProjectionChanged = { songs, index ->
            main()
            PlayerManager.applyRemoteQueueUpdate(songs, index)
        }
        if (!hosting()) {
            val artwork = LanQueueArtworkClient(OkHttpClient())
            queueArtworkClient = artwork
            LanQueueArtworkStore.install(artwork)
        }
        if (hosting()) publisher.captureCurrentSource()
        savedSpeed = PlayerManager.player.playbackParameters.speed
        PlayerManager.setPlaybackSpeed(1f, persist = false)
        PlayerManager.pauseImpl(commandSource = PlaybackCommandSource.REMOTE_SYNC, allowFadeOut = false, debugReason = "lan_audio_owner")
        PlayerManager.stopProgressUpdates()
        if (!hosting()) {
            PlayerManager.scheduleStatePersist(positionMs = snapshot.positionMs, shouldResumePlayback = false, debounceMs = 0)
            LanPlaybackBinding.guestPlayback = snapshot
            PlayerManager.localPlaylistPlaybackSource = null
        }
        LanPlaybackBinding.externalAudio = true
        LanPlaybackBinding.interruptAudio = { reason -> audioFailure(reason) }
        engine = LanMedia3AudioEngine(PlayerManager.application, !PlayerManager.allowMixedPlaybackEnabled,
            presentation::update, ::updateAudioFormat, { LanPlaybackBinding.ended() }, { audioFailure("SOURCE") },
            { audioFailure("AUDIO_SUSPENDED") }, { preparationError = "AUDIO_NOT_SEEKABLE" },
            onRefilled = playbackRefilled, resumeUnseekableLocally = hosting())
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
        LanPlayerQueueBinding.refreshVisibleSongs(PlayerManager.currentQueueFlow.value)
        LanPlayerQueueBinding.clearPendingMoves()
        LanPlayerQueueBinding.onProjectionChanged = null
        queueArtworkClient?.let { artwork -> LanQueueArtworkStore.clear(artwork); artwork.close() }
        queueArtworkClient = null
        queueArtworkHost?.close()
        queueArtworkHost = null
        PlayerManager.syncPlaybackStatsPlayingState(playing = false, reason = "lan_session_end")
        engine?.release(); engine = null
        ntp?.let { obsolete -> scope.launch { obsolete.close() } }; ntp = null
        endpoint = null; incoming = null
        displayedMediaId = null
        lastHostSource = null
        publisher.clear()
        completeAudio.clear()
        clearCover()
        mediaVolume.stop()
        val song = PlayerManager.currentSongFlow.value
        val shared = LanSharedPresentationStore.forSong(song) != null
        LanSharedPresentationStore.clear()
        val temporaryHostSong = song?.sourceStableKey?.startsWith("lan-session:") == true
        val restore = LanPlaybackBinding.guestPlayback ?: beforeSession.takeIf { temporaryHostSong }
        restore?.restore()
        LanPlaybackBinding.clear()
        LanPlaybackArtwork.update(null, null)
        PlayerManager.playbackStatus.publishPlaying(PlaybackStatusWriter.LAN, false)
        PlayerManager._playbackControlPlayingFlow.value = false
        PlayerManager._playWhenReadyFlow.value = false
        presentation.end()
        if (PlayerManager.initialized) {
            PlayerManager._playerPlaybackStateFlow.value = PlayerManager.player.playbackState
            PlayerManager.setPlaybackSpeed(savedSpeed, persist = false)
            if (shared && song === PlayerManager.currentSongFlow.value) {
                PlayerManager.syncExternalBluetoothLyrics(song)
                PlayerManager.syncLyriconSong(song)
            }
            PlayerManager.scheduleStatePersist(shouldResumePlayback = false, debounceMs = 0)
        }
    }
}
