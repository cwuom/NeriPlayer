package moe.ouom.neriplayer.platform.recognition.session

import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchConfidence
import moe.ouom.neriplayer.platform.recognition.RecognitionFailure
import moe.ouom.neriplayer.platform.recognition.RecognitionOutcome
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip

private const val TAG = "SongRecognition"

/** 听到这几个时间点各问一次：先快后稳，周围吵的时候多听几秒明显更准 */
private val attemptSeconds = listOf(6, 9, 15)
private const val CLIP_SECONDS = 15

/** 本地文件用开头这么长一段 */
internal const val FILE_SECONDS = 60

/** 前奏常常几首歌都像，先从唱起来的地方试 */
private const val FILE_FIRST_START = 30.0

/** 录音设备没坏的话，录满几秒不会比几秒多花这么久 */
private val stallTimeout = 5.seconds

/** 识别和找歌各自都有时限，这里只防万一 */
private val answerTimeout = 30.seconds

/** 淡出最长能设成三秒；投到别的设备上时可能一直没有回音，不能无限等 */
private val fadeTimeout = 4.seconds

/** 麦克风一打开就该有声音；系统声音要等用户切过去放歌 */
private val microphonePatience = 4.seconds
private val systemPatience = 60.seconds

/** 一次识别从头到尾的流程，同一时间只有一次在进行；安卓和苹果用的是同一份 */
class SongRecognitionSession(
    private val scope: CoroutineScope,
    private val ports: SongRecognitionPorts
) {
    val state: StateFlow<SongRecognitionState>
        field = MutableStateFlow(SongRecognitionState())

    /** 正在识别的声音长什么样，每秒更新几十次，和 [state] 分开免得整页跟着重画 */
    val soundprint: StateFlow<Soundprint>
        field = MutableStateFlow(Soundprint.Empty)

    private var job: Job? = null

    /** 录音设备和前台服务一次只能给一次识别用，上一次放开了下一次才能打开，不然会被一起停掉 */
    private val recorder = Mutex()

    /** 由这里暂停了播放器时才有值，记着暂停之后播放器的处境 */
    private var pausedAt: Any? = null

    /** 正在进行的那一次录音识别 */
    private var live: LiveRun? = null

    fun listenToMicrophone(audio: LiveAudio) = start(RecognitionPhase.WAITING) {
        recorder.withLock {
            silencePlayer()
            recognizeLive(audio, microphonePatience, RecognitionProblem.SILENT_MICROPHONE)
        }
    }

    fun listenToSystem(audio: LiveAudio) = start(RecognitionPhase.WAITING) {
        recorder.withLock { recognizeLive(audio, systemPatience, RecognitionProblem.SILENT_SYSTEM) }
    }

    fun readFile(uri: String) = start(RecognitionPhase.MATCHING) { recognizeFile(uri) }

    fun report(problem: RecognitionProblem) {
        if (!state.value.running) state.value = SongRecognitionState(problem = problem)
    }

    /** 换了一种听法，上一次的结果就收起来 */
    fun clear() = state.update { if (it.running) it else SongRecognitionState() }

    fun stop() = stopWith(SongRecognitionState())

    /** 页面看不到了，不能再录音，也不再问新的。已经问出去的让它答完，听出来的歌也留着，回来就能看到 */
    fun stopHearing() {
        if (state.value.phase == RecognitionPhase.MATCHING) return
        val run = live
        if (run == null || !run.answers.pending) return stopWith(run?.answers?.heard() ?: SongRecognitionState())
        run.left = true
        run.listening?.cancel()
        state.update { it.copy(phase = RecognitionPhase.MATCHING) }
        resumePlayer()
    }

    private fun stopWith(result: SongRecognitionState) {
        if (!state.value.running) return
        job?.cancel()
        finish(result)
    }

    private fun start(phase: RecognitionPhase, work: suspend () -> SongRecognitionState) {
        if (state.value.running) return
        state.value = SongRecognitionState(phase)
        job = scope.launch {
            val result = try {
                work()
            } catch (error: Exception) {
                // 自己被停掉时照常退出，结果已经由 stop 给出
                currentCoroutineContext().ensureActive()
                NPLogger.w(TAG, "recognition stopped: ${error.javaClass.simpleName} ${error.message}")
                SongRecognitionState(problem = RecognitionProblem.CAPTURE_FAILED)
            }
            // 被停掉之后才出错的，会当成普通的失败走到这里，不能盖住后来那一次
            currentCoroutineContext().ensureActive()
            finish(result)
        }
    }

    private fun finish(result: SongRecognitionState) {
        live = null
        soundprint.value = Soundprint.Empty
        state.value = result
        resumePlayer()
    }

    private suspend fun silencePlayer() {
        val player = ports.player
        if (player.shared) return
        if (player.wanted) {
            player.pause()
            pausedAt = player.standing
        }
        // 淡出期间就开始听，开头几秒听到的是自己；用户自己刚按的暂停也一样要等
        withTimeoutOrNull(fadeTimeout) { player.sounding.first { !it } }
    }

    private fun resumePlayer() {
        val before = pausedAt ?: return
        pausedAt = null
        val player = ports.player
        if (!player.shared && player.standing == before) player.resume()
    }

    private suspend fun recognizeLive(
        audio: LiveAudio,
        patience: Duration,
        silent: RecognitionProblem
    ): SongRecognitionState {
        val run = LiveRun(ClipRecording(audio.sampleRate, CLIP_SECONDS)).also { live = it }
        return try {
            // 声音那头自己结束就是用户不想听了，回到开始前的样子
            withListener(audio, run) { listenAndAsk(run, patience, silent) } ?: SongRecognitionState()
        } catch (broken: LiveAudioException) {
            // 录到一半断了，前面已经听出来的歌照样给用户看
            if (run.answers.best.songs.isEmpty()) throw broken
            NPLogger.w(TAG, "recording broke after a match: ${broken.message}")
            run.answers.best.toState()
        }
    }

    /** 边录边执行 [work]；录音先结束时返回 null，录音出错时把错误抛出来 */
    private suspend fun <T> withListener(audio: LiveAudio, run: LiveRun, work: suspend () -> T): T? {
        var result: T? = null
        try {
            coroutineScope {
                val asking = launch { result = work() }
                val listening = launch {
                    listenUntilLeft(audio, run)
                    if (!run.left) asking.cancel()
                }
                run.listening = listening
                asking.join()
                listening.cancel()
            }
        } finally {
            // 录音线程停下之前可能又交来一块
            soundprint.value = Soundprint.Empty
        }
        return result
    }

    private suspend fun listenUntilLeft(audio: LiveAudio, run: LiveRun) {
        try {
            audio.listen { block, count ->
                val more = run.recording.append(block, count)
                soundprint.value = run.recording.soundprint(block, count)
                more
            }
        } catch (broken: LiveAudioException) {
            // 切到后台时系统可能先一步收走麦克风；录音已经不要了，不能连累还在等的答复
            if (!run.left) throw broken
        }
    }

    private suspend fun listenAndAsk(
        run: LiveRun,
        patience: Duration,
        silent: RecognitionProblem
    ): SongRecognitionState = coroutineScope {
        val recording = run.recording
        withTimeoutOrNull(patience) { recording.awaitSound() } ?: return@coroutineScope SongRecognitionState(problem = silent)
        state.update { it.copy(phase = RecognitionPhase.LISTENING) }
        val filling = launch {
            recording.awaitSeconds(CLIP_SECONDS)
            state.update { it.copy(phase = RecognitionPhase.MATCHING) }
            // 麦克风已经关了，剩下的只是等答复，音乐不用再停着
            resumePlayer()
        }
        var asked = 0.0
        val answer = askUntilSure(attemptSeconds.size, run.answers) { attempt ->
            if (run.left) return@askUntilSure null
            val seconds = attemptSeconds[attempt]
            withTimeoutOrNull(seconds.seconds + stallTimeout) { recording.awaitSeconds(seconds) }
                ?: throw LiveAudioException("No more sound after ${recording.clip().seconds} s")
            // 上一次等得久时录音早就满了，同一段声音不用再问一遍
            recording.clip().takeIf { it.seconds > asked }?.also { asked = it.seconds }
        }
        filling.cancel()
        // 中途走开的只听了一小段，没认出来不算数
        if (run.left) run.answers.heard() else answer
    }

    private suspend fun recognizeFile(uri: String): SongRecognitionState {
        val clip = try {
            ports.loadFile(uri, FILE_SECONDS)
        } catch (error: IOException) {
            NPLogger.w(TAG, "file has no usable sound: ${error.message}")
            return SongRecognitionState(problem = RecognitionProblem.FILE_UNREADABLE)
        }
        val starts = fileStarts(clip.seconds)
        return askUntilSure(starts.size) { attempt ->
            clip.slice(starts[attempt], CLIP_SECONDS.toDouble()).also { soundprint.value = soundprintOf(it) }
        }
    }

    /** 逐次去问，有把握就停；都没把握时用把握最大的那一次。[clip] 返回 null 时跳过这一次 */
    private suspend fun askUntilSure(
        attempts: Int,
        answers: Answers = Answers(),
        clip: suspend (attempt: Int) -> RecognitionClip?
    ): SongRecognitionState {
        for (attempt in 0 until attempts) {
            val heard = clip(attempt) ?: continue
            answers.pending = true
            val outcome = withTimeoutOrNull(answerTimeout) { ports.recognize(heard) }
                ?: RecognitionOutcome(failure = RecognitionFailure.UNAVAILABLE)
            answers.add(outcome)
            val sure = answers.best.songs.firstOrNull()?.level == ImportMatchConfidence.HIGH
            // 被限流时继续问只会让限制更久
            if (sure || outcome.failure == RecognitionFailure.BUSY) break
        }
        return answers.best.toState()
    }
}

/** 从哪几秒开始各取一段；很短的录音只有一段 */
internal fun fileStarts(seconds: Double): List<Double> {
    val last = (seconds - CLIP_SECONDS).coerceAtLeast(0.0)
    return listOf(FILE_FIRST_START, 0.0, last).filter { it <= last }.distinct()
}

/** 一次录音识别走到哪里了 */
private class LiveRun(val recording: ClipRecording) {
    val answers = Answers()
    var listening: Job? = null

    /** 用户已经离开页面，只等最后一个答复 */
    var left = false
}

/** 一次识别里问过几遍，留下最好的那一遍 */
private class Answers {
    var best = RecognitionOutcome()
        private set

    /** 问出去了，还没有答复 */
    var pending = false

    /** 听出来的歌；还没有的话是开始前的样子，不说没认出来 */
    fun heard(): SongRecognitionState = if (worthOf(best) == 0) SongRecognitionState() else best.toState()

    /** 都没认出来时，以录得最长的最后一遍为准 */
    fun add(next: RecognitionOutcome) {
        pending = false
        if (worthOf(next) > worthOf(best) || worthOf(best) == 0) best = next
    }

    /** 能放的总好过放不了的，同一类再看把握 */
    private fun worthOf(outcome: RecognitionOutcome): Int =
        outcome.songs.firstOrNull()?.let { PLAYABLE_WORTH + it.confidence }
            ?: outcome.unplayable.firstOrNull()?.confidence?.coerceAtLeast(1) ?: 0

    private companion object {
        const val PLAYABLE_WORTH = 1_000
    }
}

private fun RecognitionOutcome.toState() = SongRecognitionState(
    songs = songs,
    unplayable = unplayable.firstOrNull(),
    problem = when {
        songs.isNotEmpty() || unplayable.isNotEmpty() -> null
        failure == RecognitionFailure.BUSY -> RecognitionProblem.BUSY
        failure == RecognitionFailure.UNAVAILABLE -> RecognitionProblem.UNAVAILABLE
        else -> RecognitionProblem.NO_MATCH
    }
)
