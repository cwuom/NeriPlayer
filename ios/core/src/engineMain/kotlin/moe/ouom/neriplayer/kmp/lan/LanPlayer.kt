package moe.ouom.neriplayer.kmp.lan

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEditResult
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.LanSessionState
import moe.ouom.neriplayer.data.model.lan.LanSharedPresentation
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.engine.lan.GuestCovers
import moe.ouom.neriplayer.engine.lan.HostCovers
import moe.ouom.neriplayer.engine.lan.LanEndpoint
import moe.ouom.neriplayer.engine.lan.LanRooms
import moe.ouom.neriplayer.engine.lan.RoomQueue
import moe.ouom.neriplayer.engine.lan.StartTiming
import moe.ouom.neriplayer.kmp.crypto.Md5
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.PlayQueue
import moe.ouom.neriplayer.kmp.playback.PlaybackDirector
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.RepeatMode
import moe.ouom.neriplayer.lanltw.core.LanNtpEstimator
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.playback.LanPreparedSource
import moe.ouom.neriplayer.lanltw.playback.LanScheduledAudioPort
import moe.ouom.neriplayer.lanltw.session.LanSessionManager

/**
 * iOS 播放器和安卓那套局域网房间之间的转接。
 *
 * 在房间里时，用户的每个操作只变成一句给房间的话；队列、放哪首、什么时候响都等房间发话。只在主线程用
 */
internal class LanPlayer(
    private val scope: CoroutineScope,
    private val player: PlayerController,
    private val platform: LanPlatform,
    private val rooms: LanRooms,
    private val resolve: suspend (Song) -> ResolvedStream,
    private val loadLyrics: suspend (Song) -> Lyrics?,
    /** 放房间里的封面，离开就清空 */
    private val coverDirectory: File,
    private val now: () -> Long,
    /** 歌词换了，或者封面、歌名后来才到 */
    private val onDetailsChanged: () -> Unit
) : LanPlaybackPort, LanScheduledAudioPort, LanAudio.Events {
    /** 房间让放的那份声音，以及它对应队列里的哪一行 */
    private data class Incoming(val track: ListenTogetherTrack, val resource: LanStreamResource, val entryId: String?)

    lateinit var session: LanSessionManager
    private val state: LanSessionState get() = session.state.value

    private var audio: LanAudio? = null
    private var clock: LanNtpEstimator? = null
    private var isHost = false
    private var songs = LanSongs()
    private var queue: RoomQueue? = null

    /** 屏幕上每一行对应房间队列里的哪一条 */
    private var rows: List<String> = emptyList()
    private var incoming: Incoming? = null
    private var endpoint: LanEndpoint? = null

    /** 已经准备好、进度条跟着它走的那份 */
    private var shownMediaId: String? = null

    /** 声音还没准备好时进度条停在哪 */
    private var heldMs = 0L

    /** 停着时上次说出去的位置，没停着是空的 */
    private var toldMs: Long? = null
    private var presentation: Pair<String, LanSharedPresentation>? = null
    private var coverJob: Job? = null
    private var ticking: Job? = null
    private var hostCovers: HostCovers? = null
    private var guestCovers: GuestCovers? = null
    private val publisher = LanPublisher(platform, resolve, loadLyrics) { id -> scope.launch { relayBroken(id, "SOURCE_CHANGED") } }

    private var command: (String, ListenTogetherTrack?, Double) -> Unit = { _, _, _ -> }
    private var sendEdit: (LanQueueEdit) -> Unit = {}
    private var audioFailure: (String) -> Unit = {}

    /** 通话结束过几次 */
    private var recoveries = 0
    private var hostTrackEnded: (ListenTogetherTrack?, Boolean) -> Unit = { _, _ -> }
    private var relayBroken: (String, String) -> Unit = { _, _ -> }
    private var refilled: (String) -> Unit = {}

    // region 进出房间

    override fun supported(): Boolean = true

    override fun begin(onCommand: (String, ListenTogetherTrack?, Double) -> Unit, onStop: () -> Unit) {
        isHost = state.hosting
        heldMs = player.positionMs()
        toldMs = null
        player.takeOver(Controls())
        command = onCommand
        queue = RoomQueue { sendEdit(it) }
        audio = LanAudio(platform, scope, now, this)
        clock = LanNtpEstimator()
        if (!isHost) guestCovers = rooms.guestCovers()
        ticking = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                audio?.keepPace()
                if (isPlaying()) player.countInRoom(positionMs())
            }
        }
    }

    override fun end() {
        val output = audio ?: return
        // 房主接着用房间里的队列；听众，还有放着别人手机里的歌时，回到自己原来那份
        val restoresQueue = !isHost || player.current.song?.isBorrowed == true
        player.giveBack(restoresQueue)
        audio = null
        output.close()
        ticking?.cancel()
        clock?.let { finished -> scope.launch { finished.close() } }
        clock = null
        hostCovers?.close()
        hostCovers = null
        guestCovers?.close()
        guestCovers = null
        publisher.clear()
        forgetPresentation()
        coverDirectory.deleteRecursively()
        queue = null
        rows = emptyList()
        songs = LanSongs()
        incoming = null
        endpoint = null
        shownMediaId = null
        heldMs = 0
        command = { _, _, _ -> }
    }

    override fun hostMediaServer(server: LanMediaServer) {
        publisher.server = server
        hostCovers?.close()
        hostCovers = HostCovers(server) { url, pixels ->
            // 成员来要小封面时在后台线程，界面那边的图片只能在主线程拿
            withContext(Dispatchers.Main) { platform.coverFile(url, pixels) }?.let { path -> File(path).run { readBytes().also { delete() } } }
        }
    }

    override fun mediaEndpoint(controlUrl: String, port: Int, token: String) {
        val next = LanEndpoint(controlUrl, port, token)
        if (endpoint != null && endpoint != next) {
            coverJob?.cancel()
            audio?.clear()
        }
        endpoint = next
        guestCovers?.connect(next)
    }

    override fun watchAudioFailure(handler: (String) -> Unit) { audioFailure = handler }
    override fun watchHostTrackEnd(handler: (ListenTogetherTrack?, Boolean) -> Unit) { hostTrackEnded = handler }
    override fun watchRelayInvalidation(handler: (mediaId: String, reason: String) -> Unit) { relayBroken = handler }
    override fun watchPlaybackRefill(handler: (String) -> Unit) { refilled = handler }
    override fun watchQueueCommands(handler: (LanQueueEdit) -> Unit) { sendEdit = handler }

    // endregion

    // region 队列

    override fun currentTrack(): ListenTogetherTrack? = queue?.current?.track ?: player.current.song?.let(songs::track)

    /** 开房间时带进去的队列。房间不认的歌略过，正在放的那首不认就没法开 */
    override fun currentQueue(): LanQueueState? {
        val own = player.current.queue
        val selected = own.current?.let(songs::track) ?: return null
        val entries = own.songs.mapNotNull(songs::track).mapIndexed { index, track -> LanQueueEntry(index.toString(36), track) }
        return LanQueueState(
            entries = entries, currentId = entries.firstOrNull { it.track.stableKey == selected.stableKey }?.id,
            repeatMode = own.repeat.toRoom(), shuffleEnabled = own.shuffled
        )
    }

    override fun sharedQueue(queue: LanQueueState) {
        val room = this.queue ?: return
        val before = room.confirmed?.currentId
        if (!room.accept(queue)) return
        hostCovers?.update(queue)
        guestCovers?.update(queue)
        val selected = room.current
        val isSameSong = selected != null && player.current.song?.let(songs::track)?.stableKey == selected.track.stableKey
        // 队列比声音先到，新歌准备好之前进度停在开头
        if (if (before == null) !isSameSong else before != selected?.id) {
            shownMediaId = null
            heldMs = 0
        }
        if (selected == null) {
            audio?.clear()
            incoming = null
            forgetPresentation()
        }
        showQueue()
    }

    override fun queueEditResult(result: LanQueueEditResult) {
        if (queue?.finish(result) == true) showQueue()
    }

    override fun queueConnectionLost() {
        queue?.forgetPending()
        showQueue()
    }

    private fun showQueue() {
        val room = queue?.shown ?: return
        val currentKey = queue?.current?.let { songs.song(it.track).key }
        val seen = HashSet<String>()
        val shown = ArrayList<Song>(room.entries.size)
        val ids = ArrayList<String>(room.entries.size)
        for (entry in room.entries) {
            val song = songs.song(entry.track)
            // 房间里同一首可以排好几次，这边每首只有一行，留正在放的那一次
            if (song.key == currentKey && entry.id != room.currentId || !seen.add(song.key)) continue
            shown += song
            ids += entry.id
        }
        rows = ids
        val next = PlayQueue(shown, ids.indexOf(room.currentId), room.repeatMode.toRepeat(), room.shuffleEnabled)
        player.reflect { if (it.queue == next) it else it.copy(queue = next) }
        refresh()
    }

    // endregion

    // region 声音

    override fun sharedStreamResource(track: ListenTogetherTrack, resource: LanStreamResource?) {
        val before = incoming
        if (before?.track?.stableKey != track.stableKey || before.resource.copy(presentation = null) != resource?.copy(presentation = null)) {
            forgetPresentation()
            audio?.clear()
        }
        incoming = resource?.let { Incoming(track, it, queue?.confirmed?.currentId) }
    }

    override suspend fun prepareSharedSource(track: ListenTogetherTrack, refresh: Boolean): LanPreparedSource = publisher.offer(track, songs.song(track))

    override fun sharedPresentationUpdates(track: ListenTogetherTrack, mediaId: String): Flow<LanSharedPresentation> = publisher.presentation(mediaId)

    override val preparedMediaId: String? get() = audio?.mediaId
    override var preparationError: String = "SOURCE"
        private set
    override val bufferedUntilSeconds: Double? get() = audio?.let { it.bufferedMs / 1000.0 }

    override suspend fun prepare(track: ListenTogetherTrack, positionSeconds: Double): Boolean {
        preparationError = "SOURCE"
        val output = audio ?: return false
        val source = incoming?.takeIf { it.track.stableKey == track.stableKey } ?: return false
        val from = endpoint ?: return false
        if (!isCurrent(source)) return refuse("SOURCE_CHANGED")
        val positionMs = (positionSeconds * 1000).toLong().coerceAtLeast(0)
        val resource = source.resource
        val sound = LanSound(resource.mediaId, resource.mimeType, resource.byteLength ?: 0, from.url(resource.mediaId), from.token, publisher.file(resource.mediaId))
        var problem: String?
        do {
            val before = recoveries
            problem = prepare(output, source, sound, positionMs)
            // 问的时候还在通话，答复回来时已经挂断了。挂断只通知一次，这时不再问一遍，就要静音到用户按播放。
            // 再问时可能又赶上一通电话，所以每次都重新记
        } while (problem == "AUDIO_SUSPENDED" && recoveries != before && incoming === source)
        if (incoming != source || endpoint != from || !isCurrent(source)) return refuse("SOURCE_CHANGED")
        if (problem != null) return refuse(problem)
        if (StartTiming.isPreview(track.channelId, track.durationMs, output.durationMs.takeIf { it > 0 })) {
            output.clear()
            return refuse("FULL_AUDIO_REQUIRED")
        }
        if (shownMediaId != resource.mediaId) {
            shownMediaId = resource.mediaId
            heldMs = positionMs
        }
        refresh()
        return true
    }

    private suspend fun prepare(output: LanAudio, source: Incoming, sound: LanSound, positionMs: Long): String? {
        // 自己找来的那份已经在手上时，换个位置就行，不用再取一遍
        val needsOwn = sound.file == null && sound.mimeType.substringBefore(';') in FOREIGN_FORMATS && output.heldMediaId != sound.mediaId
        val wasKept = !isHost && output.holdsOwnCopy && output.heldMediaId == sound.mediaId
        var problem = if (needsOwn) "AUDIO_FORMAT" else output.prepare(sound, positionMs)
        // 之前找来的那份，地址可能已经过期，或者断在了通话中间。真的装不上时清掉它，重新找一次
        if (wasKept && incoming === source && problem !in STILL_AT_HAND) {
            output.clear()
            problem = "AUDIO_FORMAT"
        }
        return if (problem == "AUDIO_FORMAT" && !isHost && incoming === source) prepareOwn(output, source, sound, positionMs) else problem
    }

    private fun refuse(code: String): Boolean {
        preparationError = code
        return false
    }

    /** 房主那份是 iPhone 放不了的格式（比如 WebM）。同一首歌自己也找得到时，用自己的，进度照样跟着房间 */
    private suspend fun prepareOwn(output: LanAudio, source: Incoming, sound: LanSound, positionMs: Long): String? {
        if (source.track.channelId == ListenTogetherChannels.LOCAL || source.track.channelId == LanSongs.SERVER) return "AUDIO_FORMAT"
        val file = try {
            platform.openFile(resolve(songs.song(source.track)).also { check(!it.isPreview) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return "AUDIO_FORMAT"
        }
        if (incoming != source) {
            file.close()
            return "SOURCE_CHANGED"
        }
        return output.prepare(LanSound(sound.mediaId, file.mimeType, file.lengthBytes, sound.url, sound.token, file), positionMs)
    }

    /** 等准备的工夫，房间可能已经换到别的歌了 */
    private fun isCurrent(source: Incoming): Boolean {
        val room = queue?.confirmed ?: return source.entryId == null
        return room.currentId == source.entryId && room.entries.any { it.id == source.entryId && it.track.stableKey == source.track.stableKey }
    }

    override fun ready(track: ListenTogetherTrack): Boolean =
        incoming?.takeIf { it.track.stableKey == track.stableKey }?.let { it.resource.mediaId == audio?.mediaId } == true

    override fun positionSeconds(): Double = (if (audio == null) player.positionMs() else positionMs()) / 1000.0

    override fun isPlaying(): Boolean {
        // 开房间时歌还在加载也算在放，房间开好了接着放
        val output = audio ?: return player.current.wantsToPlay
        return shownMediaId != null && shownMediaId == output.mediaId && output.isPlaying
    }

    /** 出声都走按时刻安排的那一套，不会用到 */
    override fun play() = Unit

    override fun pause() {
        audio?.halt()
        refresh()
    }

    override fun seek(positionSeconds: Double) { audio?.seek(positionSeconds) }

    override suspend fun setMediaVolume(value: Float) { audio?.setGain(value) }
    override fun muteHostForSleep(muted: Boolean) { audio?.setMuted(muted) }

    // endregion

    // region 按时刻出声

    override val liveNudgeSupported: Boolean get() = isPlaying()
    /** 系统按听到的时刻对齐，蓝牙和扬声器的延迟已经算进去了 */
    override val outputLatencyMs: Double get() = 0.0
    override suspend fun initializeAudio() { checkNotNull(audio) }
    override suspend fun resetAudioClock() { checkNotNull(clock).reset() }
    override suspend fun receiveProbe(message: LanMessage, receivedAt: Double): LanNtpEstimator.Estimate? = clock?.response(message, receivedAt)
    override fun updateAudioClock(offsetMs: Double, receivedAt: Double) { audio?.updateClock(offsetMs) }

    /** 安排里说的必须是手上这份声音 */
    private fun outputFor(message: LanMessage): LanAudio? {
        val source = incoming ?: return null
        return audio?.takeIf { message.scheduledAction?.audioSource == source.track.stableKey && it.mediaId == source.resource.mediaId }
    }

    override suspend fun armAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        val action = message.scheduledAction ?: return false
        return outputFor(message)?.arm(action.trackTimeSeconds) == true
    }

    override suspend fun commitAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        val action = message.scheduledAction ?: return false
        val deadline = message.serverTimeToExecute ?: return false
        return outputFor(message)?.commit(action.trackTimeSeconds, deadline, offsetMs, nudgeMs) == true
    }

    override suspend fun scheduleAudio(message: LanMessage, offsetMs: Double, nudgeMs: Int): Boolean {
        preparationError = "SOURCE"
        val action = message.scheduledAction ?: return false
        val deadline = message.serverTimeToExecute ?: return false
        val output = outputFor(message) ?: return false
        return if (action.type == "PAUSE") output.pause(action.trackTimeSeconds, deadline, offsetMs, nudgeMs) else output.play(action.trackTimeSeconds, deadline, offsetMs, nudgeMs)
    }

    override fun cancelAudioSchedule() { audio?.halt() }
    override fun changeAudioNudge(value: Int, delta: Int) { audio?.changeNudge(value) }

    override fun onAudioChanged() = refresh()
    override fun onAudioFailed() = audioFailure("SOURCE")
    override fun onAudioStalled(mediaId: String) = refilled(mediaId)

    override fun onAudioEnded() {
        // 整张列表放没放完由房主说了算
        if (!isHost) return stopForSleep(isLastSong = false)
        val room = queue?.shown ?: return
        val index = room.entries.indexOfFirst { it.id == room.currentId }
        val isLast = index >= room.entries.lastIndex
        stopForSleep(isLast)
        val next = when {
            room.repeatMode == REPEAT_ONE -> index
            !isLast -> index + 1
            room.repeatMode == REPEAT_ALL -> 0
            else -> -1
        }
        hostTrackEnded(room.entries.getOrNull(next)?.track, isLast)
    }

    override fun roomTrackEnded(lastInPlaylist: Boolean) = stopForSleep(lastInPlaylist)

    private fun stopForSleep(isLastSong: Boolean) {
        val mine = player.current
        if (!mine.sleepAtTrackEnd && !(mine.sleepAtQueueEnd && isLastSong)) return
        player.cancelInterruptionResume()
        audioFailure("SLEEP_TIMER")
        player.cancelSleep()
    }

    /** 房间的状态、声音的状态，有一样变了就重新算一遍播放按钮和时长 */
    /** 按下去是暂停还是接着放，以房间说的为准。暂停时拖进度也要准备一下，那时并没有要放 */
    private val wantsToPlay: Boolean get() = !state.audioSuspended && LanSessionManager.playPauseIntent(state) == "PAUSE"

    fun refresh() {
        val output = audio ?: return
        val room = state
        val status = when {
            player.current.song == null -> PlaybackStatus.IDLE
            room.audioSuspended -> PlaybackStatus.PAUSED
            isPlaying() -> PlaybackStatus.PLAYING
            wantsToPlay -> if (shownMediaId == null) PlaybackStatus.LOADING else PlaybackStatus.BUFFERING
            room.preparing && room.room?.playback?.track == null -> PlaybackStatus.LOADING
            else -> PlaybackStatus.PAUSED
        }
        val duration = output.durationMs.takeIf { it > 0 && shownMediaId == output.mediaId } ?: player.current.song?.durationMs ?: 0
        // 停着时位置只会被拖动。锁屏和歌词平时不来问位置，要当成跳转告诉它们
        val stoppedMs = positionMs().takeIf { status == PlaybackStatus.PAUSED }
        val seeks = if (stoppedMs != null && toldMs != null && stoppedMs != toldMs) 1 else 0
        toldMs = stoppedMs
        player.reflect {
            if (it.status == status && it.durationMs == duration && seeks == 0) it else it.copy(status = status, durationMs = duration, seeks = it.seeks + seeks)
        }
    }

    // endregion

    // region 歌词和封面

    override fun sharedPresentation(track: ListenTogetherTrack, presentation: LanSharedPresentation?) {
        val source = incoming?.takeIf { it.track.stableKey == track.stableKey } ?: return
        val shared = presentation ?: return
        val before = this.presentation?.second
        this.presentation = track.stableKey to shared
        // 自己找得到的歌保留自己这边的名字，房主改过的名字不该带进收藏
        val hasNewNames = songs.song(track).isBorrowed && songs.update(track) { it.copy(title = shared.name, artist = shared.artist, album = shared.album) }
        if (hasNewNames) showQueue()
        if (before?.copy(cover = null) != shared.copy(cover = null)) onDetailsChanged()
        shared.cover?.let { cover -> if (cover != before?.cover) fetchCover(source, cover) }
    }

    private fun fetchCover(source: Incoming, cover: LanFileResource) {
        val from = endpoint ?: return
        if (isHost || songs.song(source.track).coverUrl != null) return
        coverJob?.cancel()
        coverJob = scope.launch {
            val file = coverFile(from, cover) ?: return@launch
            if (incoming?.resource?.mediaId != source.resource.mediaId) return@launch
            if (songs.update(source.track) { it.copy(coverUrl = "file://${file.path}") }) showQueue()
        }
    }

    /** 房主一次只应付得来两份歌词和封面，人多时要排一会儿 */
    private suspend fun coverFile(from: LanEndpoint, cover: LanFileResource): File? {
        repeat(COVER_TRIES) { tried ->
            if (tried > 0) delay(COVER_RETRY_MS * tried)
            try {
                return rooms.cover(from, cover, coverDirectory)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun forgetPresentation() {
        coverJob?.cancel()
        if (presentation == null) return
        presentation = null
        onDetailsChanged()
    }

    /** 房主那边的歌词，自己没有这首歌也看得到。空表示照平时那样去找 */
    fun lyrics(song: Song): Lyrics? {
        val (key, shared) = presentation ?: return null
        if (isHost || songs.track(song)?.stableKey != key) return null
        return shared.toLyrics()
    }

    /** 队列里的小封面先问房主要，成员自己上不了网也看得到 */
    suspend fun thumbnail(url: String): String? {
        val covers = guestCovers ?: return null
        val file = File(coverDirectory, "${Md5.hex(url)}.png")
        if (file.isFile) return "file://${file.path}"
        val bytes = withTimeoutOrNull(COVER_WAIT_MS) { runCatching { covers.load(url) }.getOrNull() } ?: return null
        withContext(Dispatchers.Default) {
            coverDirectory.mkdirs()
            file.writeBytes(bytes)
        }
        return "file://${file.path}"
    }

    // endregion

    private fun positionMs(): Long {
        val output = audio
        return if (output != null && shownMediaId != null && shownMediaId == output.mediaId) output.positionMs() else heldMs
    }

    // region 用户的操作

    /** 房主收到没有队列的老式切歌时也走这里 */
    override fun step(direction: Int) { queue?.step(direction) }

    /** 别的成员拿不到这台设备上的文件，只有房主能放自己手机和服务器里的歌 */
    private fun offer(song: Song): ListenTogetherTrack? = songs.track(song)?.takeIf { track ->
        canAdd(track) || queue?.shown?.entries?.any { it.track.stableKey == track.stableKey } == true
    }

    private fun canAdd(track: ListenTogetherTrack) = isHost || (track.channelId != ListenTogetherChannels.LOCAL && track.channelId != LanSongs.SERVER)

    private fun request(intent: String, positionSeconds: Double = positionSeconds()) = command(intent, currentTrack(), positionSeconds)

    private inner class Controls : PlaybackDirector {
        /** 被来电打断的时候，房间是不是在放 */
        private var wasPlaying = false

        override fun positionMs(): Long = this@LanPlayer.positionMs()
        override val canSeek: Boolean get() = state.canSeek

        override fun play(songs: List<Song>, startIndex: Int, shuffled: Boolean) {
            val selected = songs.getOrNull(startIndex)?.let(::offer) ?: return session.reportError("QUEUE_SOURCE")
            val tracks = songs.mapNotNull(::offer)
            queue?.replace(tracks, tracks.indexOfFirst { it.stableKey == selected.stableKey }, shuffled)
        }

        override fun playNow(song: Song) {
            queue?.playNow(offer(song) ?: return session.reportError("QUEUE_SOURCE"))
        }

        override fun toggle() = request("TOGGLE")
        override fun resume() { if (!wantsToPlay) request("PLAY_PAUSE") }
        override fun pause() { if (wantsToPlay || isPlaying()) request("PAUSE") }
        override fun step(direction: Int) = this@LanPlayer.step(direction)
        override fun select(index: Int) { rows.getOrNull(index)?.let { queue?.select(it) } }
        override fun seek(positionMs: Long) = request("SEEK", positionMs / 1000.0)

        override fun insertNext(songs: List<Song>) = insert(songs, isNext = true)
        override fun append(songs: List<Song>) = insert(songs, isNext = false)
        override fun canAppend(songs: List<Song>) = songs.all { song -> this@LanPlayer.songs.track(song)?.let(::canAdd) == true }

        private fun insert(songs: List<Song>, isNext: Boolean): Int {
            val tracks = songs.mapNotNull(::offer)
            if (tracks.isEmpty() && songs.isNotEmpty()) session.reportError("QUEUE_SOURCE")
            return songs.size - tracks.size + (queue?.insert(tracks, isNext) ?: tracks.size)
        }

        override fun move(from: Int, to: Int) {
            val id = rows.getOrNull(from) ?: return
            val anchor = rows.getOrNull(to) ?: return
            if (from == to) return
            queue?.move(id, anchor, isAfter = to > from)
            showQueue()
        }

        override fun moveNext(keys: List<String>) {
            val shown = player.current.queue.songs
            queue?.moveNext(keys.mapNotNull { key -> rows.getOrNull(shown.indexOfFirst { it.key == key }) })
            showQueue()
        }

        override fun remove(keys: Set<String>) {
            val room = queue?.shown ?: return
            // 没显示出来的重复项一起删，不然删掉一行又冒出来一行
            queue?.remove(room.entries.filter { songs.song(it.track).key in keys }.map { it.id })
        }

        override fun setRepeat(mode: RepeatMode) { queue?.setMode(repeat = mode.toRoom()) }
        override fun setShuffled(isOn: Boolean) { queue?.setMode(shuffled = isOn) }
        override fun refresh(songs: List<Song>) = songs.forEach(this@LanPlayer.songs::replace)

        override fun interrupt() {
            if (!state.audioSuspended) wasPlaying = wantsToPlay || isPlaying()
            audioFailure("AUDIO_SUSPENDED")
        }
        override fun sleep() = audioFailure("SLEEP_TIMER")

        /** 房间可能在通话中才开始放。到点睡了、拔了耳机的不算，那是这台设备自己不再出声 */
        override val recoversWhenIdle: Boolean get() = !state.audioSuspended

        override fun recover() {
            if (isHost) {
                // 来电时大家本来就停着的，只找回自己的声音，不然成员之后按播放，房主也出不了声
                if (!state.audioSuspended) return
                return if (wasPlaying) request("PLAY_PAUSE") else session.sync()
            }
            recoveries++
            // 只找回自己的声音，不替大家按播放。房间停着也要说，不然房主下次开始时还当这台没有声音。
            // 房间在通话中才动起来的，这时可能还没记成中断，看房间在放或在准备、自己却没有出声就知道
            val isRoomBusy = state.room?.playback?.let { it.playing || it.preparing } == true
            if (state.audioSuspended || isRoomBusy && !isPlaying()) session.sync()
        }
    }

    // endregion

    private fun RepeatMode.toRoom(): Int = when (this) { RepeatMode.OFF -> 0; RepeatMode.ONE -> REPEAT_ONE; RepeatMode.ALL -> REPEAT_ALL }
    private fun Int.toRepeat(): RepeatMode = when (this) { REPEAT_ONE -> RepeatMode.ONE; REPEAT_ALL -> RepeatMode.ALL; else -> RepeatMode.OFF }

    private companion object {
        const val REPEAT_ONE = 1
        const val REPEAT_ALL = 2
        const val TICK_MS = 500L
        const val COVER_TRIES = 4
        const val COVER_RETRY_MS = 500L
        const val COVER_WAIT_MS = 4_000L

        /** AVPlayer 读不了的容器 */
        val FOREIGN_FORMATS = setOf("audio/webm", "audio/ogg", "audio/opus", "audio/x-matroska")

        /** 这些结果都不说明手上那份坏了 */
        val STILL_AT_HAND = setOf(null, "AUDIO_SUSPENDED", "SOURCE_CHANGED")
    }
}

/** 还没对上时间，或者房主不让，拖了也不会动 */
internal val LanSessionState.canSeek: Boolean get() = !active || synced && room?.let { hosting || it.permissions.seek } == true
