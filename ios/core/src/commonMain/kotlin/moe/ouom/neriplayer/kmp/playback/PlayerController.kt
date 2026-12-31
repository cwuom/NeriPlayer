package moe.ouom.neriplayer.kmp.playback

import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.policy.progress.LONG_FORM_PLAYBACK_MIN_DURATION_MS
import moe.ouom.neriplayer.core.player.policy.progress.resolveLongFormPlaybackPositionForPersistence
import moe.ouom.neriplayer.core.player.policy.progress.resolveLongFormPlaybackResumePosition
import moe.ouom.neriplayer.core.player.policy.skip.BiliSponsorBlockSkipTracker
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliSponsorBlockSegment
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.toNeriException

enum class PlaybackStatus { IDLE, LOADING, BUFFERING, PLAYING, PAUSED, FAILED }

data class PlayerState(
    val queue: PlayQueue = PlayQueue(),
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val durationMs: Long = 0,
    val stream: ResolvedStream? = null,
    val error: ErrorKind? = null,
    /** 上一首因为这个原因被自动跳过，界面提示一次 */
    val skippedSong: Song? = null,
    val skippedReason: ErrorKind? = null,
    /** 定时到点的时刻，0 表示没有倒计时 */
    val sleepAtMs: Long = 0,
    /** 上面那个倒计时一共定了多久 */
    val sleepTotalMs: Long = 0,
    /** 到点后把正在放的这首听完再停 */
    val sleepFinishesSong: Boolean = false,
    val sleepAtTrackEnd: Boolean = false,
    val sleepAtQueueEnd: Boolean = false,
    /** 每自动跳过一段加一，界面据此提示 */
    val skippedSegments: Int = 0,
    val rate: Float = 1f,
    /** 每次跳转加一。暂停时进度不会自己刷新，界面和锁屏靠它知道位置变了 */
    val seeks: Int = 0,
    /** 一起听时自己放不了这首，正在等房主的播放地址 */
    val awaitsRoomStream: Boolean = false,
    /** 切歌时要跳过的歌每变一次加一。队列没变，旁边是哪一首可能变了，界面靠它知道 */
    val filterChanges: Int = 0
) {
    val song: Song? get() = queue.current

    /** 播放按钮显示“暂停”的时候；加载中也算，用户点一下应该是停 */
    val wantsToPlay: Boolean
        get() = status == PlaybackStatus.PLAYING || status == PlaybackStatus.BUFFERING || status == PlaybackStatus.LOADING
}

internal fun interface StreamSource {
    suspend fun resolve(song: Song, options: PlaybackOptions): ResolvedStream
}

/** 视频里可以跳过的片段，查不到就返回空。[marked] 为 false 时只要用户自己划的，不去问网友标注的 */
internal fun interface SegmentSource {
    suspend fun segments(song: Song, stream: ResolvedStream, durationMs: Long, marked: Boolean): List<BiliSponsorBlockSegment>
}

internal interface PlaybackJournal {
    suspend fun recordPlay(song: Song)

    /** [heardMs] 是真正听的时间，不含拖动和暂停，两倍速听完三分钟的歌算一分半 */
    suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession)
    suspend fun save(name: String, value: String?)
    suspend fun load(name: String): String?

    /** 要么全写进去，要么都不写 */
    suspend fun saveTogether(values: Map<String, String?>) = values.forEach { (name, value) -> save(name, value) }

    /** 长音频听到哪了，0 表示从头 */
    suspend fun rememberPosition(song: Song, positionMs: Long) = Unit
    suspend fun rememberedPosition(song: Song): Long = 0
}

/**
 * 播放状态机：决定放哪首、什么时候准备下一首、出错怎么办，出声交给 [AudioEngine]。
 *
 * 所有方法都要在主线程调用，内部状态因此不需要加锁
 */
class PlayerController internal constructor(
    private val source: StreamSource,
    private val journal: PlaybackJournal,
    dispatcher: CoroutineDispatcher,
    /** 进队列前把用户改过的歌名和封面换上 */
    private val dress: (Song) -> Song = { it },
    /** 存队列之前换掉模组改的歌名和封面，那些只拿来显示 */
    private val plain: (Song) -> Song = { it },
    private val skips: SegmentSource = SegmentSource { _, _, _, _ -> emptyList() },
    private val watcher: PlaybackWatcher? = null,
    /** 上千首的队列转成文字要几十毫秒，不能占着主线程 */
    private val coder: CoroutineDispatcher = dispatcher,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) : AudioEngineListener {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutableState = MutableStateFlow(PlayerState())
    internal val state: StateFlow<PlayerState> = mutableState

    private var engine: AudioEngine? = null
    private val mutableOptions = MutableStateFlow(PlaybackOptions())
    internal val optionChanges: StateFlow<PlaybackOptions> = mutableOptions
    internal val options: PlaybackOptions get() = mutableOptions.value
    private var nextToken = 1L
    private var loadedToken = NO_TOKEN
    private var enqueued: EngineItem? = null
    private var loadJob: Job? = null
    private var prefetchJob: Job? = null

    /** [prefetchJob] 在准备哪一首 */
    private var preparingKey: String? = null

    /** 快放完了，或者不知道有多长。省流量时到这时才准备下一首 */
    private val nearsEnd = MutableStateFlow(false)
    private var sleepJob: Job? = null
    private var pausedByInterruption = false
    private var saveJob: Job? = null

    private var spotJob: Job? = null

    /** 库里存着的整个队列 */
    private var savedQueue: PlayQueue? = null

    /** 队列换过了，还没存进库里 */
    private var isUnsaved = false

    /** 恢复上次会话后还没真正加载，第一次点播放时从这里开始 */
    private var resumeMs = 0L

    /** 这首歌用户自己拖过进度。拖到开头也算，不能再换成上次听到的位置 */
    private var isPositionChosen = false
    private var lastPositionMs = 0L
    private var savedPositionMs = 0L
    private var retriedToken = NO_TOKEN
    private var consecutiveFailures = 0

    /** 因为断网停下来，网络恢复后接着放 */
    private var waitsForNetwork = false
    private var networkLostAtMs = 0L
    private var reconnectJob: Job? = null
    private var recordedKey: String? = null
    private var playedMs = 0L

    /** 说好了停在这里。声音可能还在淡出，这时歌正好放完也不能自己往下放 */
    private var isHeld = false

    /** 上次的队列还在，只是没读出来。这时不能拿别的歌把它盖掉 */
    var hasUnreadSession = true
        private set

    /** 还没写进数据库的收听时长，以及它属于哪首歌 */
    private var unsavedMs = 0f
    private var heardSong: Song? = null
    private var listening = ListeningSession()
    private var session: PlaySession? = null

    /** 当前视频里要跳过的片段 */
    private var segments: List<BiliSponsorBlockSegment> = emptyList()
    private val skipTracker = BiliSponsorBlockSkipTracker()
    private var segmentsJob: Job? = null

    /** 一起听的房间，没用过一起听时是 null */
    internal var room: PlaybackRoom? = null
    private val activeRoom: PlaybackRoom? get() = room?.takeIf { it.isActive }

    /** 听众和房主差一点时稍微放快或放慢来追，不改用户选的速度 */
    internal var roomRate = 1f
        private set

    /** 局域网一起听接管着播放器时不为空 */
    private var director: PlaybackDirector? = null

    /** 被接管之前自己的队列、位置和速度，离开房间时要还回来 */
    private var own: OwnPlayback? = null

    private class OwnPlayback(var queue: PlayQueue, val positionMs: Long, val rate: Float)

    val current: PlayerState get() = mutableState.value

    /** 队列由房间里的人一起定，不归这台设备自己 */
    val isShared: Boolean get() = director != null || activeRoom != null

    private val starts = signal<QueueStart>()
    private val finishes = signal<FinishedPlay>()

    private val failed = signal<FailedPlay>()
    private val sought = signal<UserSeek>()

    /** 房间让放的不算 */
    internal val queueStarts: SharedFlow<QueueStart> = starts
    internal val finishedPlays: SharedFlow<FinishedPlay> = finishes
    internal val failures: SharedFlow<FailedPlay> = failed
    internal val userSeeks: SharedFlow<UserSeek> = sought

    /** 模组能不让放某一首 */
    internal var gate: PlaybackGate? = null

    /** 切歌时跳过哪些歌 */
    internal var filter: QueueFilter? = null

    /** 队列是大家的时候，不能按一个人的名单跳 */
    private fun skipsIn(queue: PlayQueue): QueueSkips = filter?.takeUnless { isShared }?.skipsIn(queue.songs) ?: NoSkips

    /** 自动放下去的下一首，还不知道或者没有时是 null */
    private val upcoming: Song? get() = current.queue.run { upcoming(skipsIn(this)) }

    /** [queue] 里这首后面会放的那些，在队列里的位置 */
    private fun ahead(queue: PlayQueue): Sequence<Int> = skipsIn(queue).let { isSkipped -> (queue.index + 1..queue.songs.lastIndex).asSequence().filterNot(isSkipped) }

    internal fun remainingIn(queue: PlayQueue): Int = ahead(queue).count()

    /** 这首后面还有几首心动推荐会放到 */
    internal fun recommendedIn(queue: PlayQueue): Int = ahead(queue).takeWhile { queue.songs[it].key in queue.recommended }.count()

    /** 这首后面接着会放的几首，不看循环 */
    fun songsAhead(limit: Int): List<Song> = current.queue.let { queue -> ahead(queue).take(limit).map(queue.songs::get).toList() }

    /** [queue] 里这首后面第一首会放的，不看循环。后面只剩要跳过的也是 null。会从后台线程调用 */
    internal fun songAhead(queue: PlayQueue): Song? = ahead(queue).firstOrNull()?.let(queue.songs::get)

    /** [queue] 放完这首会接着放哪一首，没有就是 null。会从后台线程调用 */
    internal fun following(queue: PlayQueue): Song? = queue.takeIf { it.songs.size > 1 }?.run { advance(skipsIn(this)) }?.current

    /** 模组给正在放的和已经接好的下一首各选了什么音质，没有选过时是空的。只管那一首，断线重连还用它 */
    private var chosen: PlaybackOptions? = null
    private var chosenNext: PlaybackOptions? = null

    /** 这一轮连着被拦下的歌。随机播放会重新洗牌，所以记的是哪些歌，不是次数 */
    private val refused = HashSet<String>()

    /** 引擎说正在出声。按了暂停以后声音还要淡出一会儿，比 [PlayerState.status] 晚变 */
    internal val sounding: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /**
     * 每次用户换了主意，或者这台设备不该再响时加一：选歌、切歌、清空和撤销、暂停、来电、拔耳机、到点、进出房间都算。
     * 先联网取歌再放的，取回来时和当初对不上就不能放。自己接着放下一首、拖进度和改队列的顺序不算
     */
    var intent = 0
        private set

    /** 用户选好了要放什么，歌还要去取。返回的数留着，取回来时和 [intent] 比 */
    fun choose(): Int = ++intent

    fun attach(engine: AudioEngine) {
        this.engine = engine
    }

    fun observe(onChange: (PlayerState) -> Unit): Subscription =
        Subscription(scope.launch { state.collect { onChange(it) } })

    // region 界面操作

    /**
     * [startIndex] 小于 0 表示没有点哪一首：从头放，随机时随便挑一首，都避开要跳过的歌。
     * [playlistId] 是这些歌所在的本地歌单，不是从本地歌单放的传 0；[source] 是平台上的那一页，没有就不传。
     * [positionMs] 是第一首从哪里开始放，接着听别的设备上的列表时才有
     */
    fun play(songs: List<Song>, startIndex: Int, shuffle: Boolean, playlistId: Long = 0, source: CollectionRef? = null, positionMs: Long = 0) {
        val playable = songs.filter { it.blockedReason == null }
        if (playable.isEmpty()) return
        // 模组说放不了的不进队列，不然放到它时会停下来。从它开始放就换成后面那首
        val start = startIndex - songs.take(startIndex.coerceAtLeast(0)).count { it.blockedReason != null }
        begin(playable, start.coerceAtMost(playable.lastIndex), shuffle, playlistId, source, isFromMod = false, positionMs)
    }

    /** 模组放的一批歌，不会再拿去问模组怎么排 */
    internal fun playFromMod(songs: List<Song>, index: Int) = begin(songs, index, shuffle = false, playlistId = 0, source = null, isFromMod = true)

    private fun begin(
        songs: List<Song>, startIndex: Int, shuffle: Boolean, playlistId: Long, source: CollectionRef?, isFromMod: Boolean, positionMs: Long = 0
    ) {
        // 模组多半是先被点到、过一会儿才拿到歌，它晚来的这一下不能顶掉用户后来选的
        if (!isFromMod) intent++
        val base = if (shuffle) current.queue.copy(shuffled = true) else current.queue
        val shown = songs.map(dress)
        val start = if (startIndex < 0) opening(shown, shuffle) else startIndex
        director?.let { return it.play(shown, start, base.shuffled) }
        val queue = base.replace(shown, start, playlistId, source)
        val song = queue.current ?: return
        if (!mayControl(song)) return
        forgetFailures()
        leaveCurrent()
        update { it.copy(queue = queue) }
        persistQueue()
        start(positionMs, autoplay = true)
        tell(LocalAction.PLAY_LIST)
        if (startIndex < 0) notePassed(if (queue.shuffled) emptyList() else shown.take(start))
        val plain = if (queue.shuffled) shown.distinctBy { it.key } else queue.songs
        starts.tryEmit(QueueStart(plain, plain.indexOfFirst { it.key == song.key }, isFromMod))
    }

    /** 播放整个列表时从哪一首开始 */
    private fun opening(songs: List<Song>, shuffle: Boolean): Int {
        val isSkipped = skipsIn(PlayQueue(songs))
        if (!shuffle) return songs.indices.firstOrNull { !isSkipped(it) } ?: 0
        // 要跳过的通常没几首，随手抽几次就能抽到，不用把上万首都判一遍。每首能放的机会一样
        repeat(OPENING_TRIES) { songs.indices.random().let { if (!isSkipped(it)) return it } }
        return songs.indices.filterNot(isSkipped).randomOrNull() ?: 0
    }

    /** 往前切完以后，说一声越过了哪些 */
    private fun notePassed(passed: List<Song>) {
        if (!isShared) filter?.onPassed(passed, current.song)
    }

    /** 放到这里停下了。紧跟着的那几首也轮到过，再往后的可能是绕了一圈才停下的，已经说过 */
    private fun noteEnd() {
        val passed = current.queue.run { skippedAhead(skipsIn(this)) }
        if (passed.isNotEmpty()) filter?.onPassed(passed, playing = null)
    }

    /** 一起听的听众可能没有控制权；不在房间里时总是可以 */
    private fun mayControl(song: Song? = null): Boolean = activeRoom?.allows(song) != false

    private fun tell(action: LocalAction) {
        activeRoom?.onAction(action, current, positionMs())
    }

    fun togglePlay() {
        director?.let { return it.toggle() }
        if (current.wantsToPlay) pause() else resume()
    }

    /** 播放途中因断网停下的歌，网络恢复后接着放；用户自己停的不动，隔太久的也不动，免得几小时后突然响起来 */
    fun onNetworkAvailable() {
        if (!waitsForNetwork || current.status != PlaybackStatus.FAILED) return
        if (now() - networkLostAtMs > AUTO_RESUME_MS) waitsForNetwork = false else start(resumeMs, autoplay = true)
    }

    /** 用户又动手了，之前的失败不再算数 */
    private fun forgetFailures() {
        consecutiveFailures = 0
        retriedToken = NO_TOKEN
        refused.clear()
        stopWaitingForNetwork()
    }

    private fun stopWaitingForNetwork() {
        waitsForNetwork = false
        reconnectJob?.cancel()
    }

    fun resume() {
        if (!current.wantsToPlay) intent++
        resumeHere()
    }

    private fun resumeHere() {
        director?.let { return it.resume() }
        if (current.song == null || activeRoom?.resumesFromSafetyPause() == true || !mayControl()) return
        resumeNow()
        tell(LocalAction.PLAY)
    }

    /** 系统可能先停住引擎才通知来电，是否在播放由停住前的状态决定 */
    fun beginInterruption(wasPlaying: Boolean) {
        intent++
        val shouldResume = pausedByInterruption || wasPlaying || director?.recoversWhenIdle == true
        interruptPlayback(wasPlaying)
        // 中断本身也会调用 pause，只有之后的暂停才应该取消恢复
        pausedByInterruption = shouldResume
    }

    fun cancelInterruptionResume() {
        pausedByInterruption = false
    }

    fun resumeAfterInterruption() {
        if (!pausedByInterruption) return
        cancelInterruptionResume()
        director?.recover() ?: resumeHere()
    }

    private fun resumeNow() {
        val state = current
        val song = state.song ?: return
        forgetFailures()
        if (loadedToken == NO_TOKEN || state.status == PlaybackStatus.FAILED || state.status == PlaybackStatus.IDLE) {
            start(resumeMs, autoplay = true)
        } else {
            // 整个列表放完后停在最后一首的开头，上一次播放已经收尾，再放算新的一次
            if (session == null) state.stream?.let { openSession(song, it, lastPositionMs) }
            isHeld = false
            engine?.play()
            update { it.copy(status = PlaybackStatus.PLAYING) }
        }
    }

    fun pause() {
        intent++
        cancelInterruptionResume()
        director?.let { return it.pause() }
        if (!mayControl()) return
        pauseNow()
        tell(LocalAction.PAUSE)
    }

    /** 定时、来电和拔耳机：这台设备一定要停。房主停了大家一起停，听众停了房间照常 */
    private fun pauseHere() {
        val room = activeRoom
        if (director == null && (room == null || room.isController)) return pause()
        intent++
        director?.let { return it.interrupt() }
        pauseNow()
        room?.onSafetyPause()
    }

    /** 听歌识曲要开麦克风。正在取歌的、断网等着接上的、挂断后要接着放的都作罢，录到一半才不会响起来 */
    internal fun keepSilent() {
        intent++
        cancelInterruptionResume()
        stopWaitingForNetwork()
        if (current.wantsToPlay) pause()
    }

    private fun pauseNow() {
        val state = current
        if (state.status == PlaybackStatus.LOADING) {
            loadJob?.cancel()
            resumeMs = lastPositionMs
            loadedToken = NO_TOKEN
        }
        stopWaitingForNetwork()
        isHeld = true
        engine?.pause()
        // 还在加载时，上一首已经让开，这一下就把它停住了，之后也不会再有消息
        if (loadedToken == NO_TOKEN) sounding.value = false
        if (state.song != null) update { it.copy(status = PlaybackStatus.PAUSED, awaitsRoomStream = false) }
        flushListening()
        persistPosition()
        session?.let { watcher?.onPaused(it) }
    }

    fun next() {
        director?.let { intent++; return it.step(1) }
        val before = current.queue
        val queue = before.skipForward(skipsIn(before)) ?: return
        if (!mayControl(queue.current)) return
        intent++
        forgetFailures()
        moveTo(queue, autoplay = true)
        notePassed(queue.passedSince(before))
        tell(LocalAction.NEXT)
    }

    /** “上一首”按键：和系统自带的播放器一样，放过几秒以后先回到这首的开头 */
    fun previous() = if (positionMs() > RESTART_THRESHOLD_MS) seekTo(0) else stepBack()

    /** 直接去上一首，不管这首放了多久。滑动和模组说的“上一首”是这个意思，和安卓一样 */
    fun stepBack() {
        director?.let { intent++; return it.step(-1) }
        val queue = current.queue.run { skipBackward(skipsIn(this)) } ?: return
        if (!mayControl(queue.current)) return
        intent++
        forgetFailures()
        moveTo(queue, autoplay = true)
        notePassed(emptyList())
        tell(LocalAction.PREVIOUS)
    }

    /** 滑到旁边露出来的那一首，和 [songBeside] 是同一首 */
    fun slide(distance: Int) {
        val target = current.queue.run { indexBeside(distance, skipsIn(this)) } ?: return
        if (isShared) jumpTo(target) else if (distance > 0) next() else stepBack()
    }

    fun jumpTo(index: Int) {
        director?.let {
            if (index == current.queue.index) return resume()
            intent++
            return it.select(index)
        }
        val queue = current.queue.jumpTo(index) ?: return
        // 刚打开应用时还没加载，点正在放的那首也是从上次的位置接着听
        if (queue.index == current.queue.index) return resume()
        if (!mayControl(queue.current)) return
        intent++
        forgetFailures()
        moveTo(queue, autoplay = true)
        tell(LocalAction.JUMP)
    }

    /** 立刻放这一首，原来的队列留着，放完接着放后面的 */
    fun playNow(song: Song) {
        val queue = current.queue
        if (queue.current == null) return play(listOf(song), 0, shuffle = false)
        if (queue.current?.key == song.key) return resume()
        intent++
        director?.let { return it.playNow(dress(song)) }
        val placed = queue.insertNext(listOf(dress(song)))
        val target = placed.jumpTo(placed.index + 1) ?: return
        if (!mayControl(target.current)) return
        forgetFailures()
        moveTo(target, autoplay = true)
        tell(LocalAction.PLAY_LIST)
    }

    fun seekTo(positionMs: Long) {
        val song = current.song
        val by = director
        if (by != null) {
            if (!by.canSeek) return
            by.seek(positionMs.coerceAtLeast(0))
        } else {
            if (!mayControl()) return
            seekNow(positionMs)
            tell(LocalAction.SEEK)
        }
        if (song != null) sought.tryEmit(UserSeek(song, positionMs.coerceAtLeast(0)))
    }

    /** 现在能不能拖进度。房主不让听众控制时，拖了也不会动 */
    val canSeek: Boolean get() = director?.canSeek ?: (activeRoom?.acceptsControl != false)

    /** 现在能不能换歌：队列里不止一首，房间也让换 */
    val canStep: Boolean get() = current.queue.songs.size > 1 && activeRoom?.acceptsControl != false

    /** 往后切 [distance] 次放的那一首，负数往前。没有，或者要等重新洗牌才知道时是 null */
    fun songBeside(distance: Int): Song? = current.queue.run { indexBeside(distance, skipsIn(this))?.let(songs::getOrNull) }

    private fun seekNow(positionMs: Long) {
        val duration = current.durationMs
        val target = if (duration > 0) positionMs.coerceIn(0, duration) else positionMs.coerceAtLeast(0)
        lastPositionMs = target
        isPositionChosen = true
        session?.positionMs = target
        if (loadedToken == NO_TOKEN) resumeMs = target else engine?.seek(target)
        update { it.copy(seeks = it.seeks + 1) }
        persistPosition()
    }

    fun positionMs(): Long = when {
        // 直播没有第几秒，断开重连也总是从现在接着听
        current.song?.isStation == true -> 0
        else -> director?.positionMs() ?: if (loadedToken == NO_TOKEN) resumeMs else engine?.positionMs() ?: lastPositionMs
    }

    /** 返回局域网房间没收的有几首，[append] 和 [enqueue] 也一样 */
    fun playNext(songs: List<Song>): Int = songs.map(dress).let { list -> director?.insertNext(list) ?: queued { it.insertNext(list) } }

    fun append(songs: List<Song>): Int = songs.map(dress).let { list -> director?.append(list) ?: queued { it.append(list) } }

    fun enqueue(songs: List<Song>): Int = songs.map(dress).let { list -> director?.append(list) ?: queued { it.enqueue(list) } }

    private fun queued(add: (PlayQueue) -> PlayQueue): Int {
        change(block = add)
        return 0
    }

    /** 现在能不能往队列里加歌，云端房间的房主可以不让 */
    val canQueue: Boolean get() = activeRoom?.acceptsControl != false

    /**
     * 整个队列换成 [wanted]，正在放的不断，漏掉了就放回最前面。[expected] 是打乱之前的顺序，
     * 队列已经和它不一样，或者开始和别人一起听了，就不动，返回 false
     */
    internal fun rearrange(expected: List<Song>, wanted: List<Song>): Boolean {
        val queue = current.queue
        if (isShared || !queue.isInOrder(expected.map { it.key })) return false
        edit { it.rearranged(wanted.map(dress)) }
        return true
    }

    /** 歌名或封面改了，队列里的那一首跟着换，不影响播放 */
    fun updateSong(song: Song) = updateSongs(listOf(song))

    /** 一次改了很多首时，队列只换一遍、只存一遍 */
    fun updateSongs(songs: List<Song>) {
        val changed = songs.associateBy { it.key }
        director?.refresh(songs)
        own?.let { it.queue = it.queue.withDetails(changed) }
        val queue = current.queue.withDetails(changed)
        if (queue === current.queue) return if (own != null) persistQueue() else Unit
        val before = upcoming
        update { it.copy(queue = queue) }
        persistQueue()
        // 歌手改了，要不要跳过可能跟着变
        if (upcoming?.key != before?.key) aimAgain()
    }

    fun moveItem(from: Int, to: Int) = director?.move(from, to) ?: change { it.move(from, to) }

    /** 清空后面的以后，还能不能用 [putBack] 全加回来。只有房主放得了的歌，成员清掉就加不回来了 */
    fun canPutBack(before: PlayQueue): Boolean = director?.canAppend(before.run { songs.drop(index + 1) }) ?: true

    /** 撤销清空，[before] 是清空之前的样子 */
    fun putBack(before: PlayQueue) {
        intent++
        director?.append(before.run { songs.drop(index + 1) }) ?: change { it.putBack(before) }
    }

    fun clearUpcoming() {
        intent++
        director?.remove(current.queue.run { songs.drop(index + 1).mapTo(HashSet()) { it.key } }) ?: change { it.dropUpcoming() }
    }

    fun removeItem(key: String) {
        director?.let { return it.remove(setOf(key)) }
        val before = current
        if (before.song?.key != key) return change { it.remove(key) }
        dropCurrent(before.queue.remove(key), following = before.queue.index)
    }

    /** 多选删除；正在放的也被删掉时接着放后面那首 */
    fun removeItems(keys: List<String>) {
        director?.let { return it.remove(keys.toSet()) }
        val before = current
        val removed = keys.toSet()
        if (before.song?.key !in removed) return change { it.removeAll(removed) }
        dropCurrent(before.queue.removeAll(removed), following = before.queue.run { songs.take(index).count { it.key !in removed } })
    }

    /** 正在放的那首被删掉了，[left] 是删完之后的样子，原来排在它后面的歌现在从 [following] 开始 */
    private fun dropCurrent(left: PlayQueue, following: Int) {
        val queue = left.settled(skipsIn(left))
        if (queue.current == null) return clear()
        if (!mayControl(queue.current)) return
        moveTo(queue, autoplay = current.wantsToPlay)
        // 后面的都要跳过，才会往前找
        notePassed(queue.songs.take(if (queue.index >= following) queue.index else queue.songs.size).drop(following))
        tell(LocalAction.PLAY_LIST)
    }

    /** 从队列里挑几首，挪到当前歌后面 */
    fun playNextFromQueue(keys: List<String>) {
        director?.let { return it.moveNext(keys) }
        val picked = keys.toSet()
        change { queue -> queue.insertNext(queue.songs.filter { it.key in picked }) }
    }

    fun clear() {
        intent++
        // 房间里总得有歌在放，清空只能由离开房间来做
        director?.let { return it.remove(current.queue.songs.mapNotNullTo(HashSet()) { song -> song.key.takeIf { it != current.song?.key } }) }
        if (activeRoom != null) return change { it.keepOnlyCurrent() }
        cancelInterruptionResume()
        stopWaitingForNetwork()
        leaveCurrent()
        loadJob?.cancel()
        prefetchJob?.cancel()
        stopSound()
        loadedToken = NO_TOKEN
        enqueued = null
        resumeMs = 0
        lastPositionMs = 0
        update { it.copy(queue = PlayQueue(repeat = it.queue.repeat, shuffled = it.queue.shuffled), status = PlaybackStatus.IDLE, stream = null, durationMs = 0, error = null) }
        persistQueue()
        persistPosition()
    }

    fun setRepeat(mode: RepeatMode) = director?.setRepeat(mode) ?: change(LocalAction.MODE) { it.copy(repeat = mode) }

    fun cycleRepeat() = setRepeat(
        when (current.queue.repeat) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
    )

    fun toggleShuffle() = director?.setShuffled(!current.queue.shuffled) ?: change(LocalAction.MODE) { if (it.shuffled) it.unshuffle() else it.shuffle() }

    /** 局域网房间里大家都是原速 */
    fun changeRate(rate: Float) {
        if (director != null) return
        val value = rate.coerceIn(0.25f, 3f)
        update { it.copy(rate = value) }
        engine?.setRate(value * roomRate)
    }

    /** 从下一次加载开始生效；[reloadCurrent] 时当前歌原地换音质 */
    fun changeOptions(value: PlaybackOptions, reloadCurrent: Boolean) {
        val before = options
        if (before == value) return
        mutableOptions.value = value
        // 用户自己换了音质就听用户的，模组选的不再算数。只是换了网络时不要求重新加载
        val playing = chosen ?: before
        if (reloadCurrent) chosen = null
        if (director != null) return
        if (before.skipsSegments != value.skipsSegments) loadSegments()
        if (before.sources == value.sources) return
        dropEnqueued()
        val platform = soundPlatform ?: return
        if (reloadCurrent && loadedToken != NO_TOKEN && playing.quality(platform) != value.quality(platform)) {
            start(positionMs(), autoplay = current.wantsToPlay, isContinuing = true)
        } else {
            schedulePrefetch()
        }
    }

    /** 声音实际来自哪家。网易云的歌换成了哔哩哔哩的声音时，音质也归那边管 */
    private val soundPlatform: Platform? get() = current.stream?.replacement?.takeIf { it == Platform.BILIBILI } ?: current.song?.platform

    /** [platform] 的音质在别处改了，正在放它的歌就原地换过去 */
    fun qualityChanged(platform: Platform) {
        if (director != null) return
        dropEnqueued()
        if (soundPlatform == platform && loadedToken != NO_TOKEN) start(positionMs(), autoplay = current.wantsToPlay, isContinuing = true)
        else schedulePrefetch()
    }

    // endregion

    // region 定时

    fun sleepAfter(minutes: Int, finishesSong: Boolean) {
        sleepJob?.cancel()
        val waitMs = minutes.coerceAtLeast(1) * 60_000L
        update { it.copy(sleepAtMs = now() + waitMs, sleepTotalMs = waitMs, sleepFinishesSong = finishesSong, sleepAtTrackEnd = false, sleepAtQueueEnd = false) }
        sleepJob = scope.launch {
            delay(waitMs)
            // 到点时已经停着，没有哪一首可以等；电台放不到头，等不来结尾
            if (finishesSong && current.wantsToPlay && current.song?.isStation != true) return@launch sleepAtTrackEnd()
            intent++
            cancelInterruptionResume()
            cancelSleep()
            director?.sleep() ?: pauseHere()
        }
        schedulePrefetch()
    }

    fun sleepAtTrackEnd() = sleepAtEnd { it.copy(sleepAtTrackEnd = true) }

    /** 放完队列最后一首就停，开着列表循环也不再从头来 */
    fun sleepAtQueueEnd() = sleepAtEnd { it.copy(sleepAtQueueEnd = true) }

    private fun sleepAtEnd(mark: (PlayerState) -> PlayerState) {
        sleepJob?.cancel()
        sleepJob = null
        update { mark(it.copy(sleepAtMs = 0, sleepFinishesSong = false, sleepAtTrackEnd = false, sleepAtQueueEnd = false)) }
        // 已经接好的下一首会直接响起来，先撤掉
        if (stopsAfterCurrent) dropEnqueued() else schedulePrefetch()
    }

    fun cancelSleep() {
        sleepJob?.cancel()
        sleepJob = null
        update { it.copy(sleepAtMs = 0, sleepFinishesSong = false, sleepAtTrackEnd = false, sleepAtQueueEnd = false) }
        schedulePrefetch()
    }

    /** 说好放到这里就停，现在停下了 */
    private fun finishSleepAtEnd() {
        cancelInterruptionResume()
        update { it.copy(sleepAtTrackEnd = false, sleepAtQueueEnd = false) }
    }

    private val stopsAfterCurrent: Boolean
        get() = current.let { it.sleepAtTrackEnd || (it.sleepAtQueueEnd && songAhead(it.queue) == null) }

    // endregion

    // region 心动模式

    /** 先把模式打开，推荐的歌随后由 [addRecommendations] 补进来 */
    internal fun startHeartbeat() = edit { it.startHeartbeat() }

    internal fun stopHeartbeat() = edit { it.stopHeartbeat() }

    internal fun addRecommendations(songs: List<Song>) = edit { it.addRecommendations(songs.map(dress)) }

    // endregion

    fun consumeSkipNotice() = update { it.copy(skippedSong = null, skippedReason = null) }

    // endregion

    // region 局域网房间接管

    /** 自己的声音停下，从此队列和播放状态都由 [by] 说了算 */
    internal fun takeOver(by: PlaybackDirector) {
        if (director != null) return
        intent++
        cancelInterruptionResume()
        val position = positionMs()
        pauseNow()
        leaveCurrent()
        listOf(loadJob, prefetchJob, segmentsJob).forEach { it?.cancel() }
        segments = emptyList()
        stopSound()
        enqueued = null
        loadedToken = NO_TOKEN
        resumeMs = position
        lastPositionMs = position
        persistPosition()
        own = OwnPlayback(current.queue, position, current.rate)
        director = by
        update { it.copy(stream = null, error = null, rate = 1f) }
    }

    /** 听众离开后回到自己原来的队列；房主接着用房间里的，停在刚才的位置 */
    internal fun giveBack(restoresQueue: Boolean) {
        val before = own ?: return
        intent++
        cancelInterruptionResume()
        val position = if (restoresQueue) before.positionMs else positionMs()
        flushListening()
        recordedKey = null
        director = null
        own = null
        resumeMs = position
        lastPositionMs = position
        update {
            val queue = if (restoresQueue) before.queue else it.queue.continuing(before.queue)
            it.copy(
                queue = queue, status = if (queue.current == null) PlaybackStatus.IDLE else PlaybackStatus.PAUSED, durationMs = queue.current?.durationMs ?: 0,
                stream = null, error = null, rate = before.rate, seeks = it.seeks + 1
            )
        }
        persistQueue()
        persistPosition()
        // 进房间之前没读出来的，现在接着读
        if (hasUnreadSession && current.song == null) scope.launch { restoreSession() }
    }

    /** 房间的样子变了 */
    internal fun reflect(change: (PlayerState) -> PlayerState) {
        if (director == null) return
        val key = current.song?.key
        val before = current.song
        update(change)
        if (current.song?.key == key) return
        if (before != null) isNearEnd(lastPositionMs, before.durationMs).let { finishes.tryEmit(FinishedPlay(before, playedMs, completed = it, ended = it)) }
        beginSession()
        lastPositionMs = 0
    }

    /** 房间里听的也算进听歌统计。别人手机里的歌这边没有，不记 */
    internal fun countInRoom(positionMs: Long) {
        val delta = positionMs - lastPositionMs
        lastPositionMs = positionMs
        if (director == null || delta !in 1..PROGRESS_JUMP_MS || current.song?.isBorrowed != false) return
        playedMs += delta
        countListening(delta.toFloat())
        recordPlayIfHeard()
    }

    // endregion

    // region 房间发来的指令，都不会再传回房间

    /** 换成房间的队列并从头放 [index] 那首 */
    internal fun playRoomQueue(songs: List<Song>, index: Int) {
        val queue = roomQueue(songs, index)
        if (queue.current == null) return
        forgetFailures()
        leaveCurrent()
        update { it.copy(queue = queue) }
        persistQueue()
        start(positionMs = 0, autoplay = true, isRemote = true)
    }

    /** 只换队列，正在放的不受影响 */
    internal fun placeRoomQueue(songs: List<Song>, index: Int) = edit { roomQueue(songs, index) }

    private fun roomQueue(songs: List<Song>, index: Int): PlayQueue {
        val target = songs.getOrNull(index)?.key
        val unique = songs.map(dress).distinctBy { it.key }
        return current.queue.copy(
            songs = unique, index = unique.indexOfFirst { it.key == target }.coerceAtLeast(if (unique.isEmpty()) -1 else 0),
            naturalOrder = emptyList(), playlistId = 0, source = null, heartbeat = false, recommended = emptySet()
        )
    }

    internal fun setRoomMode(repeat: RepeatMode?, shuffled: Boolean?) = edit {
        it.copy(repeat = repeat ?: it.repeat, shuffled = shuffled ?: it.shuffled, naturalOrder = if (shuffled == false) emptyList() else it.naturalOrder)
    }

    internal fun resumeForRoom() = resumeNow()

    internal fun pauseForRoom() = pauseNow()

    internal fun seekForRoom(positionMs: Long) = seekNow(positionMs)

    internal fun setRoomRate(value: Float) {
        if (roomRate == value) return
        roomRate = value
        engine?.setRate(current.rate * value)
    }

    /** 进出房间：接好的下一首作废，由房间决定放什么；离开后照旧自己接 */
    internal fun onRoomChanged() {
        // 队列成了大家的就不再跳过谁，旁边是哪一首也跟着变
        update { it.copy(filterChanges = it.filterChanges + 1) }
        if (activeRoom != null) {
            // 进房间之前点的歌，取回来时不能再换掉大家的队列
            intent++
            dropEnqueued()
        } else {
            schedulePrefetch()
        }
        if (activeRoom == null && current.awaitsRoomStream) pauseNow()
    }

    // endregion

    // region 加载

    /** 用户改队列：要有权限，改完告诉房间 */
    private fun change(action: LocalAction = LocalAction.QUEUE, block: (PlayQueue) -> PlayQueue) {
        if (!mayControl()) return
        val before = current.queue
        edit(block)
        if (current.queue != before) tell(action)
    }

    private fun edit(change: (PlayQueue) -> PlayQueue) {
        if (director != null) return
        val queue = change(current.queue)
        if (queue == current.queue) return
        val wasEmpty = current.queue.current == null
        update { it.copy(queue = queue) }
        persistQueue()
        if (wasEmpty && queue.current != null) {
            resumeMs = 0
            persistPosition()
            update { it.copy(status = PlaybackStatus.PAUSED, durationMs = queue.current?.durationMs ?: 0) }
            return
        }
        aimAgain()
    }

    /** 要跳过的歌变了 */
    internal fun onFilterChanged() {
        update { it.copy(filterChanges = it.filterChanges + 1) }
        aimAgain()
    }

    /** 下一首可能换了，接好的对不上就重新接 */
    private fun aimAgain() {
        // 挪动以后正在放的成了最后一首，下一首没变也不能再接着放
        if (stopsAfterCurrent) return dropEnqueued()
        val aimedKey = enqueued?.song?.key ?: preparingKey?.takeIf { prefetchJob?.isActive == true }
        if (aimedKey == upcoming?.key) return
        dropEnqueued()
        schedulePrefetch()
    }

    private fun moveTo(queue: PlayQueue, autoplay: Boolean) {
        val ready = enqueued?.takeIf { !asksFirst }
        val target = queue.current ?: return
        leaveCurrent()
        update { it.copy(queue = queue) }
        persistQueue()
        // 下一首已经接好，直接切过去，不用再等一次网络
        if (ready != null && ready.song.key == target.key && autoplay && loadedToken != NO_TOKEN) {
            loadJob?.cancel()
            engine?.skipToEnqueued()
            engine?.play()
            adopt(ready, PlaybackStatus.PLAYING)
            return
        }
        start(0, autoplay)
    }

    private val asksFirst: Boolean get() = gate?.asks == true && !isShared

    /** 开始或者不再有模组要问放不放、选音质。已经接好的下一首是照原来的办法准备的，重新来 */
    internal fun onGateChanged() {
        if (gate?.choosesQuality != true) chosen = null
        dropEnqueued()
        schedulePrefetch()
    }

    /** 和别人一起听时放的是大家的，不问模组 */
    private suspend fun choose(song: Song): PlaybackOptions? = gate?.takeIf { it.choosesQuality && !isShared }?.chosen(song, options)

    /** 边问边找播放地址，允许时听歌的人不用多等。不让放时返回 null，正在找的地址也不找了 */
    private suspend fun resolveUnlessRefused(song: Song): ResolvedStream? {
        val wanted = choose(song).also { chosen = it } ?: options
        val found = runCatching { resolveIfAllowed(song, wanted) ?: return null }
        val error = found.exceptionOrNull()
        if (error is CancellationException || error is AwaitsRoomStreamException || found.getOrNull()?.isPreview == false || isShared) return found.getOrThrow()
        return when (gate?.limited(song, found.getOrNull()).takeUnless { isShared }) {
            LimitAnswer.SKIP -> null
            LimitAnswer.STOP -> throw StoppedByGateException(error)
            else -> found.getOrThrow()
        }
    }

    private suspend fun resolveIfAllowed(song: Song, wanted: PlaybackOptions): ResolvedStream? {
        val gate = gate?.takeIf { asksFirst } ?: return source.resolve(song, wanted)
        return coroutineScope {
            val answer = async { runCatching { source.resolve(song, wanted) } }
            // 等的工夫加入了房间，这首歌就由不得模组
            if (gate.mayPlay(song) || isShared) return@coroutineScope answer.await().getOrThrow()
            answer.cancel()
            null
        }
    }

    /** 模组不让放，换下一首。这不算播放失败，也不会因为单曲循环停在这里 */
    private fun skipRefused(song: Song) {
        refused += song.key
        val queue = current.queue
        val isSkipped = skipsIn(queue)
        val isWholeQueue = queue.songs.indices.all { queue.songs[it].key in refused || isSkipped(it) }
        val sleeps = stopsAfterCurrent
        val stays = isWholeQueue || sleeps || !current.wantsToPlay
        val next = if (stays) null else if (queue.repeat == RepeatMode.ONE) queue.skipForward(isSkipped) else queue.advance(isSkipped)
        if (next != null) {
            leaveCurrent()
            update { it.copy(queue = next) }
            persistQueue()
            start(0, autoplay = true)
            return notePassed(next.passedSince(queue))
        }
        if (!stays || isWholeQueue || (sleeps && current.sleepAtQueueEnd)) noteEnd()
        if (sleeps) finishSleepAtEnd()
        finishSession()
        stopSound()
        update { it.copy(status = PlaybackStatus.PAUSED) }
        if (!isWholeQueue) return
        refused.clear()
        gate?.onAllRefused()
    }

    /** [isRemote] 是房间让放的，进度听房间的，不用这台设备上次听到的位置；[isContinuing] 是同一首接着放，不用再问模组 */
    private fun start(positionMs: Long, autoplay: Boolean, isRemote: Boolean = false, isContinuing: Boolean = false) {
        val song = current.song ?: return
        val output = engine ?: return
        loadJob?.cancel()
        prefetchJob?.cancel()
        reconnectJob?.cancel()
        enqueued = null
        loadedToken = NO_TOKEN
        isHeld = !autoplay
        resumeMs = positionMs
        lastPositionMs = positionMs
        persistPosition()
        output.prepareForLoad()
        update {
            it.copy(
                status = if (autoplay) PlaybackStatus.LOADING else PlaybackStatus.PAUSED,
                stream = null,
                error = null,
                durationMs = song.durationMs,
                awaitsRoomStream = false
            )
        }
        loadJob = scope.launch {
            val stream = try {
                if (isRemote) chosen = null
                (if (isRemote || isContinuing) source.resolve(song, chosen ?: options) else resolveUnlessRefused(song)) ?: return@launch skipRefused(song)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AwaitsRoomStreamException) {
                stopSound()
                update { it.copy(awaitsRoomStream = true) }
                return@launch
            } catch (stopped: StoppedByGateException) {
                stopSound()
                stopAsAsked(stopped.cause)
                return@launch
            } catch (error: Throwable) {
                handleFailure(song, error.toNeriException().kind, hadStream = false)
                return@launch
            }
            refused.clear()
            // 取流期间用户可能已经拖过进度
            val isDecided = resumeMs > 0 || isPositionChosen || isRemote || activeRoom?.isController == false
            val from = if (isDecided) resumeMs else longResumePosition(song)
            resumeMs = from
            lastPositionMs = from
            val item = EngineItem(nextToken++, song, stream)
            loadedToken = item.token
            nearsEnd.value = false
            beginTracking(song, from, stream)
            update { it.copy(stream = stream) }
            output.load(item, from, autoplay)
            output.setRate(current.rate * roomRate)
            loadSegments()
        }
    }

    /** 引擎停下时不再淡出，也不会再来报一次 */
    private fun stopSound() {
        engine?.stop()
        sounding.value = false
    }

    /** 长音频上次听到的位置，不够长或从头听起时是 0 */
    private suspend fun longResumePosition(song: Song): Long {
        if (!options.resumesLongItems || song.durationMs < LONG_FORM_PLAYBACK_MIN_DURATION_MS) return 0
        val remembered = ignoringFailure { journal.rememberedPosition(song) } ?: 0L
        return resolveLongFormPlaybackResumePosition(true, song.durationMs, requestedPositionMs = 0, rememberedPositionMs = remembered)
    }

    /** 换歌前收尾：记下长音频的位置，结束这一次收听 */
    private fun leaveCurrent() {
        if (loadedToken != NO_TOKEN) rememberLongPosition()
        isPositionChosen = false
        // 这首重试过，和下一首没有关系
        retriedToken = NO_TOKEN
        finishSession()
    }

    /** 已经在引擎里的条目变成当前歌 */
    private fun adopt(item: EngineItem, status: PlaybackStatus) {
        enqueued = null
        chosen = chosenNext
        chosenNext = null
        loadedToken = item.token
        nearsEnd.value = false
        isHeld = status != PlaybackStatus.PLAYING
        resumeMs = 0
        lastPositionMs = 0
        consecutiveFailures = 0
        persistPosition()
        beginTracking(item.song, 0, item.stream)
        update {
            it.copy(status = status, stream = item.stream, error = null, durationMs = item.song.durationMs)
        }
        loadSegments()
        schedulePrefetch()
    }

    private fun beginTracking(song: Song, positionMs: Long, stream: ResolvedStream) {
        val same = session?.takeIf { it.song.key == song.key && positionMs > 0 }
        if (recordedKey != song.key || positionMs == 0L) beginSession()
        if (same != null) {
            same.stream = stream
            return
        }
        finishSession()
        openSession(song, stream, positionMs)
    }

    /** 自然放完：最后一次进度可能停在结尾前面一点，也算听到头了 */
    private fun finishCurrent() {
        isPositionChosen = false
        retriedToken = NO_TOKEN
        lastPositionMs = maxOf(lastPositionMs, current.durationMs)
        rememberLongPosition()
        finishSession(completed = true)
    }

    private fun openSession(song: Song, stream: ResolvedStream, positionMs: Long) {
        session = PlaySession(song, stream, now()).also { it.positionMs = positionMs }
    }

    private fun finishSession(completed: Boolean = false) {
        val finished = session ?: return
        session = null
        val isComplete = completed || finished.isNearEnd
        watcher?.onFinished(finished, isComplete)
        finishes.tryEmit(FinishedPlay(finished.song, finished.heardMs.toLong(), isComplete, ended = completed))
    }

    /** 换歌、重放和单曲循环的每一遍都算新的一次播放 */
    private fun beginSession() {
        flushListening()
        recordedKey = null
        playedMs = 0
        listening = ListeningSession(current.queue.playlistId)
    }

    private fun dropEnqueued() {
        prefetchJob?.cancel()
        if (enqueued == null) return
        enqueued = null
        engine?.enqueueNext(null)
    }

    /** 当前歌稳定播放后再准备下一首，连续切歌时不会为每一首都发请求 */
    private fun schedulePrefetch() {
        prefetchJob?.cancel()
        val state = current
        // 要问模组的歌轮到它时才问，提前接好就等于没问
        if (activeRoom != null || stopsAfterCurrent || loadedToken == NO_TOKEN || enqueued != null || asksFirst) return
        val song = upcoming ?: return
        // 电台放不到头，等着也没有下一首；它自己也要到点再连
        if (state.song?.isStation == true || song.isStation) return
        preparingKey = song.key
        prefetchJob = scope.launch {
            delay(PREFETCH_DELAY_MS)
            combine(nearsEnd, mutableOptions) { isNear, options -> isNear || !options.preparesLate }.first { it }
            // 要从中间接着放的长音频不能提前接在后面，轮到它时再加载
            if (longResumePosition(song) > 0) return@launch
            val wanted = choose(song)
            val stream = try {
                source.resolve(song, wanted ?: options)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // 轮到它时会正式再试一次，这里失败不用提示
                return@launch
            }
            if (upcoming?.key != song.key || loadedToken == NO_TOKEN || asksFirst) return@launch
            // 只有试听的要等轮到它时再问模组，提前接好就问不到了
            if (stream.isPreview && gate?.asksWhenLimited == true) return@launch
            val item = EngineItem(nextToken++, song, stream)
            chosenNext = wanted
            enqueued = item
            engine?.enqueueNext(item)
        }
    }

    // endregion

    // region 引擎回调

    override fun onPlaybackChanged(token: Long, playing: Boolean, buffering: Boolean) {
        if (token != loadedToken) return
        sounding.value = playing
        val status = when {
            playing -> PlaybackStatus.PLAYING
            // 停着的时候不会缓冲，这是按下暂停、声音还没淡完时来的
            buffering && !isHeld -> PlaybackStatus.BUFFERING
            else -> PlaybackStatus.PAUSED
        }
        if (current.status != status) update { it.copy(status = status) }
        if (playing && enqueued == null && prefetchJob?.isActive != true) schedulePrefetch()
    }

    override fun onProgress(token: Long, positionMs: Long, durationMs: Long) {
        if (token != loadedToken) return
        val delta = positionMs - lastPositionMs
        if (delta in 1..PROGRESS_JUMP_MS) {
            playedMs += delta
            countListening(delta / current.rate.coerceAtLeast(0.1f))
        }
        lastPositionMs = positionMs
        session?.let {
            it.positionMs = positionMs
            if (durationMs > 0) it.durationMs = durationMs
        }
        // 跳过片尾等于放完了，当前歌曲已经换掉，后面的不能再记到它头上。停着拖进片尾先不跳，接着放时再说
        if (!isHeld && skipSegment(positionMs, durationMs)) return
        if (durationMs > 0 && durationMs != current.durationMs) update { it.copy(durationMs = durationMs) }
        // 真正放出几秒才算恢复；刚报开始就清零的话，每首都一放就断时会把整个队列跳完
        if (playedMs > RETRY_RESET_MS) {
            retriedToken = NO_TOKEN
            consecutiveFailures = 0
            waitsForNetwork = false
        }
        recordPlayIfHeard()
        nearsEnd.value = isNearEnd(positionMs)
        refreshStaleEnqueued(durationMs - positionMs)
        if (kotlin.math.abs(positionMs - savedPositionMs) >= SAVE_POSITION_EVERY_MS) persistPosition()
    }

    /** 会被跳过的片尾不算在内，不然跳过去时下一首还没备好 */
    private fun isNearEnd(positionMs: Long): Boolean {
        val durationMs = current.durationMs
        // 首尾相接的几段会一口气跳完，从最早的那段算起
        var end = durationMs
        for (part in segments.sortedByDescending { it.endMs }) {
            if (part.endMs >= if (end == durationMs) durationMs - SEGMENT_TAIL_MS else end) end = minOf(end, part.startMs)
        }
        return durationMs <= 0 || (end - positionMs) / current.rate <= LATE_PREFETCH_MS
    }

    private fun recordPlayIfHeard() {
        val song = current.song ?: return
        if (playedMs < COUNT_AS_PLAYED_MS || recordedKey == song.key) return
        recordedKey = song.key
        scope.launch { ignoringFailure { journal.recordPlay(song) } }
    }

    private fun countListening(heardMs: Float) {
        val song = current.song ?: return
        if (heardSong?.key != song.key) flushListening()
        heardSong = song
        session?.let {
            it.heardMs += heardMs
            watcher?.onHeard(it)
        }
        unsavedMs += heardMs
        if (unsavedMs >= LISTENING_CHUNK_MS) flushListening()
    }

    private fun flushListening() {
        val song = heardSong
        val heardMs = unsavedMs.toLong()
        unsavedMs = 0f
        heardSong = null
        if (song == null || heardMs < 1_000) return
        val session = listening
        scope.launch { ignoringFailure { journal.recordListening(song, heardMs, session) } }
    }

    /** 平台的播放地址会过期，长曲快放完时换一次新的 */
    private fun refreshStaleEnqueued(remainingMs: Long) {
        val item = enqueued ?: return
        if (item.stream.isLocalFile || remainingMs !in 1..REFRESH_WINDOW_MS) return
        if (now() - item.stream.resolvedAtMs < STREAM_FRESH_MS) return
        dropEnqueued()
        schedulePrefetch()
    }

    override fun onEnded(token: Long) {
        if (token != loadedToken) return
        endCurrent()
        // 放到头停住的，引擎当成换歌时的停顿，不会来报
        if (isHeld) sounding.value = false
    }

    private fun endCurrent() {
        activeRoom?.let { return finishInRoom(it) }
        val finishedStream = current.stream
        finishCurrent()
        val stays = stopsAfterCurrent || isHeld
        val endsHere = current.sleepAtTrackEnd
        if (stopsAfterCurrent) finishSleepAtEnd()
        val before = current.queue
        val queue = before.advance(skipsIn(before))
        val repeats = queue?.repeat == RepeatMode.ONE
        // 说好放完这首就停，后面又没有别的能放，跳过的那些就还没有轮到
        val isLastWanted = endsHere && (queue == null || queue.current?.key == before.current?.key)
        if (queue == null && !isLastWanted) noteEnd()
        if (stays && queue != null && !repeats) {
            update { it.copy(queue = queue) }
            persistQueue()
            start(0, autoplay = false)
            if (!isLastWanted) notePassed(queue.passedSince(before))
            return
        }
        if (queue == null || stays) {
            // 停在开头，再点播放就从头开始
            isHeld = true
            engine?.pause()
            engine?.seek(0)
            lastPositionMs = 0
            beginSession()
            update { it.copy(status = PlaybackStatus.PAUSED, seeks = it.seeks + 1) }
            persistPosition()
            return
        }
        if (repeats) {
            beginSession()
            lastPositionMs = 0
            queue.current?.let { song -> finishedStream?.let { openSession(song, it, 0) } }
            engine?.seek(0)
            engine?.play()
            update { it.copy(seeks = it.seeks + 1) }
            return
        }
        moveTo(queue, autoplay = true)
        notePassed(queue.passedSince(before))
    }

    /** 停在结尾，等房间告诉大家放哪首。听众到点要睡觉时只停自己这台 */
    private fun finishInRoom(room: PlaybackRoom) {
        finishCurrent()
        val state = current
        val sleeps = stopsAfterCurrent
        // 房主按了暂停，声音还没淡完就放到了头，大家也停着
        val paused = isHeld
        if (sleeps) {
            cancelInterruptionResume()
            isHeld = true
        }
        engine?.pause()
        update { it.copy(status = PlaybackStatus.PAUSED, sleepAtTrackEnd = it.sleepAtTrackEnd && !sleeps, sleepAtQueueEnd = it.sleepAtQueueEnd && !sleeps) }
        if (sleeps && !room.isController) return room.onSafetyPause()
        val queue = state.queue
        val next = when {
            queue.repeat == RepeatMode.ONE -> queue.index
            queue.index < queue.songs.lastIndex -> queue.index + 1
            queue.repeat == RepeatMode.ALL -> 0
            else -> null
        }
        room.onFinished(next ?: queue.index, continues = next != null && !sleeps && !paused, positionMs = lastPositionMs)
    }

    override fun onAdvanced(token: Long) {
        val item = enqueued?.takeIf { it.token == token } ?: return
        val before = current.queue
        // 已经响起来的是接好的那一首。名单正好在这时到期的话，重新算的下一首可能是别的
        val queue = before.jumpTo(before.songs.indexOfFirst { it.key == item.song.key }) ?: return
        finishCurrent()
        update { it.copy(queue = queue) }
        persistQueue()
        // 按了暂停、声音还没淡完就接上了下一首，停着的样子不变
        adopt(item, if (isHeld) PlaybackStatus.PAUSED else PlaybackStatus.PLAYING)
        notePassed(queue.passedSince(before))
    }

    internal fun loadSegments() {
        segmentsJob?.cancel()
        segments = emptyList()
        skipTracker.reset()
        val state = current
        val stream = state.stream ?: return
        val song = state.song?.takeIf { it.platform == Platform.BILIBILI } ?: return
        val token = loadedToken
        segmentsJob = scope.launch {
            val found = ignoringFailure { skips.segments(song, stream, state.durationMs, options.skipsSegments) }.orEmpty()
            if (token == loadedToken) segments = found
        }
    }

    /** 返回这首是不是因此放完了 */
    private fun skipSegment(positionMs: Long, durationMs: Long): Boolean {
        // 听众的进度跟着房间走，自己跳了反而会被拉回来
        if (segments.isEmpty() || activeRoom?.isController == false) return false
        val target = skipTracker.nextSkipPosition(segments, positionMs, durationMs) ?: return false
        update { it.copy(skippedSegments = it.skippedSegments + 1) }
        // 片尾一直到结束的，直接算放完；跳到最末尾播放器不一定会报结束
        if (durationMs > 0 && target >= durationMs - SEGMENT_TAIL_MS) {
            endCurrent()
            return true
        }
        seekNow(target)
        tell(LocalAction.SEEK)
        return false
    }

    override fun onFailed(token: Long, message: String, network: Boolean) {
        if (enqueued?.token == token) return dropEnqueued()
        if (token != loadedToken) return
        val song = current.song ?: return
        val autoplay = current.wantsToPlay
        // 地址过期最常见，换一个新地址从断点接着放；同一处再失败才算真的放不了
        if (retriedToken == NO_TOKEN) {
            retriedToken = token
            playedMs = 0
            start(lastPositionMs, autoplay, isContinuing = true)
        } else {
            retriedToken = NO_TOKEN
            handleFailure(song, if (network) ErrorKind.OFFLINE else ErrorKind.UNKNOWN, hadStream = true)
        }
    }

    override fun onInterrupted() = beginInterruption(current.wantsToPlay || director != null)

    fun onOutputDisconnected() {
        intent++
        cancelInterruptionResume()
        interruptPlayback()
    }

    private fun interruptPlayback(wasPlaying: Boolean = false) {
        if (waitsForNetwork) stopWaitingForNetwork()
        if (wasPlaying || current.wantsToPlay || director != null) pauseHere()
    }

    private fun handleFailure(song: Song, kind: ErrorKind, hadStream: Boolean) {
        consecutiveFailures++
        // 断网时换下一首也一样放不了，停在原地等用户重试
        if (kind == ErrorKind.OFFLINE || kind == ErrorKind.TIMEOUT) return stopAfterFailure(kind, networkDown = true)
        val failure = FailedPlay(song, kind, hadStream)
        failed.tryEmit(failure)
        if (!current.wantsToPlay || isShared || !askAboutFailure(failure)) moveOnAfterFailure(song, kind)
    }

    /** 模组说停在这一首。放不了的照样说明原因，只有试听的就只是停下 */
    private fun stopAsAsked(failure: Throwable?) {
        if (failure != null) return stopAfterFailure(failure.toNeriException().kind, networkDown = false)
        finishSession()
        update { it.copy(status = PlaybackStatus.PAUSED) }
    }

    /** 有模组要管这首放不了的歌。等它回答的工夫用户换了歌或者停了，就不再动 */
    private fun askAboutFailure(failure: FailedPlay): Boolean {
        val gate = gate ?: return false
        val asking = Job(scope.coroutineContext[Job])
        val isAsked = gate.onFailure(CoroutineScope(scope.coroutineContext + asking), failure, consecutiveFailures) { answer ->
            asking.complete()
            when (answer) {
                FailureAnswer.RETRY -> start(lastPositionMs, autoplay = true, isContinuing = true)
                FailureAnswer.SKIP -> moveOnAfterFailure(failure.song, failure.kind)
                FailureAnswer.STOP -> stopAfterFailure(failure.kind, networkDown = false)
            }
        }
        if (!isAsked) {
            asking.cancel()
            return false
        }
        loadJob = asking
        loadedToken = NO_TOKEN
        resumeMs = lastPositionMs
        update { it.copy(status = PlaybackStatus.LOADING) }
        return true
    }

    private fun moveOnAfterFailure(song: Song, kind: ErrorKind) {
        if (stopsAfterCurrent) {
            if (current.sleepAtQueueEnd) noteEnd()
            finishSleepAtEnd()
            return stopAfterFailure(kind, networkDown = false)
        }
        val queue = current.queue
        // 别的歌都要跳过时，绕一圈又是放不了的这一首
        val next = queue.takeIf { it.repeat != RepeatMode.ONE }?.advance(skipsIn(queue))?.takeIf { it.current?.key != song.key }
        // 听众放不了时留在这一首，换歌是房间的事
        val mayMoveOn = activeRoom?.isController != false
        if (!current.wantsToPlay || !mayMoveOn || next == null || consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            if (current.wantsToPlay && next == null && queue.repeat != RepeatMode.ONE) noteEnd()
            return stopAfterFailure(kind, networkDown = false)
        }
        leaveCurrent()
        update { it.copy(queue = next, skippedSong = song, skippedReason = kind) }
        persistQueue()
        start(0, autoplay = true)
        notePassed(next.passedSince(queue))
        tell(LocalAction.NEXT)
    }

    private fun stopAfterFailure(kind: ErrorKind, networkDown: Boolean) {
        val autoplay = current.wantsToPlay
        finishSession()
        // 重试以后又放了一段，或者拖过进度，恢复时要从最后那里接着放
        if (loadedToken != NO_TOKEN) resumeMs = lastPositionMs
        // 之后再放是新的一次，该有自己的一次重试
        retriedToken = NO_TOKEN
        loadedToken = NO_TOKEN
        if (!waitsForNetwork) networkLostAtMs = now()
        waitsForNetwork = autoplay && networkDown
        stopSound()
        update { it.copy(status = PlaybackStatus.FAILED, error = kind) }
        if (waitsForNetwork) reconnectJob = scope.launch {
            // 信号弱的时候系统一直说“有网”，等不到恢复的通知，只能自己隔一会儿试一次
            delay(RECONNECT_EVERY_MS)
            onNetworkAvailable()
        }
    }

    // endregion

    // region 会话保存

    suspend fun restoreSession() {
        // 房间里的队列不是自己的，等离开了再读
        if (current.song != null || director != null) return
        hasUnreadSession = true
        val (payload, oldPosition, place) = readSession() ?: return
        val stored = withContext(coder) { runCatching { LenientJson.decodeFromString(PlayQueue.serializer(), payload) }.getOrNull() } ?: return
        val spot = place?.let(::PlaySpot)
        val (saved, savedMs) = if (spot != null) stored.at(spot) else stored to (oldPosition?.toLongOrNull() ?: 0L)
        val queue = if (options.keepsMode) saved else saved.stopHeartbeat().let { if (it.shuffled) it.unshuffle() else it }.copy(repeat = RepeatMode.OFF)
        val song = queue.current
        if (song == null) {
            // 有歌却不知道放到哪一首的，不算空的
            hasUnreadSession = queue.songs.isNotEmpty()
            return
        }
        val position = if (options.keepsPosition && !song.isStation) savedMs.coerceAtLeast(0) else 0L
        if (director != null) return
        // 读取期间用户可能已经点了别的歌，点完又清空的也算
        val isOutdated = !hasUnreadSession || current.song != null
        hasUnreadSession = false
        if (isOutdated) return
        if (!isUnsaved && spot != null) savedQueue = stored
        // 粘贴链接来的歌不知道有多长，不能当成 0 秒
        resumeMs = if (song.durationMs > 0) position.coerceAtMost(song.durationMs) else position
        lastPositionMs = resumeMs
        update { it.copy(queue = queue, status = PlaybackStatus.PAUSED, durationMs = song.durationMs) }
    }

    /** 有一条读不出来就先不接着放：缺了它去接会放错歌，之后还会把存着的盖掉。多半只是一时读不了，隔一会儿再试一次 */
    private suspend fun readSession(): Triple<String, String?, String?>? {
        repeat(SESSION_READS) { round ->
            if (round > 0) delay(SESSION_RETRY_MS)
            try {
                val queue = journal.load(KEY_QUEUE)
                if (queue == null) {
                    hasUnreadSession = false
                    return null
                }
                // 以前的版本把进度单独存着，新版本存的时候会删掉它。它还在，说明最后是旧版本存的，另一条已经过时，读不读得出来都不要紧
                val oldPosition = journal.load(KEY_POSITION)
                return Triple(queue, oldPosition, if (oldPosition == null) journal.load(KEY_SPOT) else null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // 不用另外处理：再读一次，还读不出来就从空队列开始。只要没放别的歌，存着的就一直留着，下次打开再读
            }
        }
        return null
    }

    /** 队列里的歌换个样子显示。不影响播放，也不用重新存 */
    internal fun relabel(change: (Song) -> Song) {
        own?.let { it.queue = it.queue.relabeled(change) }
        val queue = current.queue.relabeled(change)
        if (queue !== current.queue) update { it.copy(queue = queue) }
    }

    /** 进入后台前调用，保证被系统结束后还能接着放 */
    suspend fun persistNow() {
        persistPosition()
        if (isUnsaved) persistQueue(waitMs = 0)
        // 存到一半又暂停或换歌，会换成新的一次保存，要等到最后那次
        do {
            val jobs = saveJob to spotJob
            jobs.first?.join()
            jobs.second?.join()
        } while (jobs != saveJob to spotJob)
    }

    private fun persistQueue(waitMs: Long = SAVE_DEBOUNCE_MS) {
        // 自己放了别的，上次没读出来的那份就不要了，之后清空也要存下去
        if ((own?.queue ?: current.queue).songs.isNotEmpty()) hasUnreadSession = false
        // 上次的列表没读出来时手上是空的，存下去会把它盖掉
        if (hasUnreadSession) return
        isUnsaved = true
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(waitMs)
            // 在局域网房间里时，存的仍是自己的队列
            val queue = own?.queue ?: current.queue
            ignoringFailure {
                // 多数时候只是换了一首，不用把整个队列再写一遍
                if (savedQueue?.differsOnlyInSpot(queue) == true) {
                    journal.save(KEY_SPOT, spotIn(queue))
                } else {
                    val payload = withContext(coder) { LenientJson.encodeToString(PlayQueue.serializer(), queue.relabeled(plain)) }
                    savedQueue = null
                    journal.saveTogether(mapOf(KEY_QUEUE to payload, KEY_SPOT to spotIn(queue), KEY_POSITION to null))
                    savedQueue = queue
                }
                isUnsaved = false
            }
        }
    }

    /** 放到第几首、第几毫秒、是哪一首。三样写在一条里，写到一半被系统结束时，才不会拿这一首的进度去放另一首 */
    private fun spotIn(queue: PlayQueue): String? = queue.current?.let { PlaySpot(queue.index, own?.positionMs ?: ownPositionMs, it.key).toString() }

    private val ownPositionMs: Long get() = if (loadedToken == NO_TOKEN) resumeMs else lastPositionMs

    private fun persistPosition() {
        // 上次的列表没读出来时手上没有歌，这时存下去会把上次放到哪里抹掉
        if (director != null || current.song == null) return
        savedPositionMs = ownPositionMs
        if (loadedToken != NO_TOKEN) rememberLongPosition()
        val queue = current.queue
        // 上次的队列还没读出来时也会走到这里，不能拿空的盖掉它
        val spot = spotIn(queue) ?: return
        // 队列还没存进去时单独记位置，会和库里旧的那份对不上
        if (savedQueue?.differsOnlyInSpot(queue) != true) return persistQueue()
        spotJob = scope.launch { ignoringFailure { journal.save(KEY_SPOT, spot) } }
    }

    private fun rememberLongPosition() {
        val song = current.song ?: return
        val position = resolveLongFormPlaybackPositionForPersistence(options.resumesLongItems, current.durationMs, lastPositionMs) ?: return
        // 刚放几秒时历史里还没有这一首，写了也会被清零
        if (recordedKey != song.key) return
        scope.launch { ignoringFailure { journal.rememberPosition(song, position) } }
    }

    // endregion

    private inline fun update(change: (PlayerState) -> PlayerState) {
        mutableState.value = change(mutableState.value)
    }

    /** 记录类写入失败不影响播放 */
    private suspend fun <T> ignoringFailure(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

    internal fun close() = scope.cancel()

    private companion object {
        const val NO_TOKEN = 0L
        const val KEY_QUEUE = "playback_queue"
        const val KEY_SPOT = "playback_spot"
        const val KEY_POSITION = "playback_position"
        const val RESTART_THRESHOLD_MS = 3_000L
        const val PREFETCH_DELAY_MS = 4_000L
        const val LATE_PREFETCH_MS = 30_000L
        const val PROGRESS_JUMP_MS = 3_000L
        const val COUNT_AS_PLAYED_MS = 10_000L
        const val RETRY_RESET_MS = 5_000L
        const val LISTENING_CHUNK_MS = 30_000f
        const val SAVE_POSITION_EVERY_MS = 10_000L
        const val SAVE_DEBOUNCE_MS = 400L
        const val SESSION_READS = 2
        const val SESSION_RETRY_MS = 500L
        const val REFRESH_WINDOW_MS = 40_000L
        const val STREAM_FRESH_MS = 10 * 60_000L
        const val MAX_CONSECUTIVE_FAILURES = 5
        const val OPENING_TRIES = 16
        const val AUTO_RESUME_MS = 5 * 60_000L
        const val RECONNECT_EVERY_MS = 15_000L
        const val SEGMENT_TAIL_MS = 1_000L
    }
}

/** 界面不再需要时必须 [cancel]，否则回调一直存在 */
class Subscription internal constructor(private val job: Job) {
    fun cancel() = job.cancel()
}
