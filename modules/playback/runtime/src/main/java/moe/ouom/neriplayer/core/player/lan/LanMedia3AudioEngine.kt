@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan

import androidx.annotation.VisibleForTesting
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.engine.PlaybackExtractorsFactory
import moe.ouom.neriplayer.core.player.lan.timing.LanHardwareRenderersFactory
import moe.ouom.neriplayer.core.player.lan.timing.LanOutputPhaseLogGate
import moe.ouom.neriplayer.core.player.lan.timing.LanPrerollMediaAnchor
import moe.ouom.neriplayer.core.player.lan.timing.LanRoomOutputTiming
import moe.ouom.neriplayer.core.player.lifecycle.buildLanAudioLoadControl
import moe.ouom.neriplayer.data.model.lan.LanAction
import moe.ouom.neriplayer.lanltw.audio.LanAudioState
import moe.ouom.neriplayer.lanltw.core.LanSchedule
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.net.Proxy
import java.io.File
import android.net.Uri
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToLong
import moe.ouom.neriplayer.network.http.logHttpDiagnostics

internal class LanMedia3AudioEngine(
    context: Context,
    handleAudioFocus: Boolean,
    private val onState: (LanAudioState, Int, Boolean) -> Unit,
    private val onFormat: (Format) -> Unit,
    private val onEnded: () -> Unit,
    private val onError: () -> Unit,
    private val onInterrupted: () -> Unit = {},
    private val onSeekUnavailable: () -> Unit = {},
    private val onRefilled: ((String) -> Unit)? = null,
    private val resumeUnseekableLocally: Boolean = false,
    private val holdFocus: (ownSounds: Int, inPlayerOrder: (() -> Unit) -> Unit) -> Unit = { _, _ -> },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder().logHttpDiagnostics("lan-audio").proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    private val calls = LanProgressiveCalls(http)
    private val localSources = DefaultDataSource.Factory(context)
    private val timing = LanRoomOutputTiming()
    private val player = ExoPlayer.Builder(context, LanHardwareRenderersFactory(context, timing.hardware)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON))
        .setLoadControl(buildLanAudioLoadControl())
        .setAudioAttributes(AudioAttributes.DEFAULT, handleAudioFocus)
        .build()
    private var handlesAudioFocus = handleAudioFocus
    private var generation = 0L
    private var preparing = false
    private var nudgeJob: Job? = null
    private var currentNudgeMs = 0
    private data class ArmedPlayback(
        val generation: Long, val mediaId: String, val source: String, val positionMs: Long, val nudgeMs: Int,
        val mediaAnchor: LanPrerollMediaAnchor,
        var commitAuthorized: Boolean = false
    )
    private var armedPlayback: ArmedPlayback? = null
    private var prerollOutputUsed = false

    @VisibleForTesting
    internal val outputTimingForTest: LanRoomOutputTiming get() = timing

    @VisibleForTesting
    internal fun markPrerollOutputUsedForTest() {
        prerollOutputUsed = true
    }

    private var committedOutputGeneration: Long? = null

    @VisibleForTesting
    internal fun markOutputCommittedForTest() {
        committedOutputGeneration = generation
    }

    private var focusLossReported = false
    private var reportedErrorGeneration = Long.MIN_VALUE
    private var sleepMuted = false
    private val stalls = LanAudioStallDiagnostics()
    private val phaseLog = LanOutputPhaseLogGate()
    private var activeSource: String? = null
    private var reportedAudioFormat: Format? = null
    val mediaId: String? get() = player.currentMediaItem?.mediaId
    val audioFormat: Format? get() = player.audioFormat
    val bufferedUntilSeconds: Double get() = player.bufferedPosition / 1000.0
    val positionSeconds: Double get() = (armedPlayback?.takeIf { it.generation == generation && !it.commitAuthorized }?.positionMs
        ?: timing.upcomingPositionMs(now()) ?: player.currentPosition)
        .coerceIn(0, actualDurationMs() ?: Long.MAX_VALUE) / 1000.0
    val playing: Boolean get() = player.isPlaying && timing.upcomingPositionMs(now()) == null &&
        !timing.hardware.holdingMusic(generation, now())
    val liveNudgeSupported: Boolean get() = committedOutputGeneration == generation && !preparing && playing &&
        timing.hardware.liveNudgeSupported(generation, now().toDouble())
    val seekable: Boolean get() = player.isCurrentMediaItemSeekable
    val seekableDurationMs: Long? get() = actualDurationMs()
        ?.takeIf { seekable && !player.isCurrentMediaItemDynamic }

    init {
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                val wasAwaitingRefill = stalls.awaitingRefill
                if (activeSource != null && stalls.reportRebuffer(
                        playing = player.isPlaying,
                        playWhenReady = player.playWhenReady,
                        buffering = player.playbackState == Player.STATE_BUFFERING
                    )
                ) NPLogger.w(LOG_TAG, "media rebuffer ${diagnostics()}")
                if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                    if (player.playbackState == Player.STATE_BUFFERING) {
                        timing.discardSamples()
                    } else if (player.playbackState == Player.STATE_ENDED) clearTiming()
                }
                if (!wasAwaitingRefill && stalls.awaitingRefill && !preparing &&
                    committedOutputGeneration == generation && onRefilled != null) {
                    // 断流时先暂停本机并通知全房间等待，不等缺失的数据到达后才重新对齐
                    committedOutputGeneration = null
                    applyOutputVolume()
                    player.pause()
                    activeSource?.let(onRefilled)
                }
                handleRefill()
                if (player.isPlaying) timing.resumeOutput(generation, now())
                publish()
                if (activeSource != null && events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED &&
                    player.playWhenReady) {
                    onEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                NPLogger.w(LOG_TAG, "room audio error code=${error.errorCodeName} preparing=$preparing ${diagnostics()}", error)
                if (!preparing && activeSource != null) reportError()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) focusLossReported = false
                // 失去焦点后，来电转为永久失去、或本类再次 pause()，Media3 都会再报一遍；再次播放之前都不是新的中断
                if (activeSource != null && !focusLossReported && !playWhenReady &&
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                    NPLogger.i(LOG_TAG, "audio focus lost, room audio interrupted")
                    reportInterruption()
                }
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                if (activeSource != null && player.playWhenReady &&
                    playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
                    NPLogger.i(LOG_TAG, "transient audio focus loss, room audio interrupted")
                    player.pause()
                    reportInterruption()
                }
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long
            ) {
                if (activeSource == null || !stalls.reportUnderrun()) return
                val sinkBufferMs = bufferSizeMs.takeUnless { it == C.TIME_UNSET }
                NPLogger.w(LOG_TAG, "audio sink underrun sinkBytes=$bufferSize sinkBufferMs=$sinkBufferMs " +
                    "elapsedSinceFeedMs=$elapsedSinceLastFeedMs ${diagnostics()}")
            }
        })
        scope.launch {
            while (isActive) {
                if (committedOutputLost()) {
                    // 播放器自己暂停时先等它说明原因：失去焦点只中断本机，断流让房间重新对齐，都不是故障
                    if (timing.hardware.prerollPausedByPlayer(generation)) awaitPlayerEvents()
                    if (committedOutputLost()) reportLostOutput()
                }
                if (player.isPlaying) {
                    if (nudgeJob?.isActive != true) observeOutput()
                    publish()
                }
                delay(if (player.playWhenReady) 200 else 500)
            }
        }
    }

    private fun observeOutput() {
        val elapsed = now()
        timing.observe(generation, elapsed)
        if (committedOutputGeneration != generation) return
        val error = timing.errorMs
        if (!phaseLog.due(generation, elapsed, hasValue = error != null)) return
        NPLogger.i(LOG_TAG, "stage=output-phase generation=$generation positionMs=${player.currentPosition} " +
            "phaseErrorMs=$error output=${timing.hardware.status} nudgeMs=$currentNudgeMs")
    }

    fun updateRoomClock(offsetMs: Double, elapsedMs: Long) = timing.updateClock(offsetMs, elapsedMs)

    /** 播放线程先暂停输出，再把原因发到主线程；在两边的队尾各排一次队，轮到时原因已经送达 */
    private suspend fun awaitPlayerEvents() {
        withTimeoutOrNull(PLAYER_EVENTS_TIMEOUT_MS) {
            suspendCancellableCoroutine { waiting ->
                Handler(player.playbackLooper).post { mainHandler.post { waiting.resume(Unit) } }
            }
        }
    }

    private fun committedOutputLost(): Boolean =
        committedOutputGeneration == generation && !timing.hardware.prerollValid(generation)

    private fun reportLostOutput() {
        val starved = timing.hardware.prerollStarved(generation)
        committedOutputGeneration = null
        player.pause()
        val id = activeSource
        if (starved && onRefilled != null && id != null) onRefilled(id) else reportError()
    }

    private fun reportInterruption() {
        // 已按中断上报，同一次暂停不再算作输出丢失
        committedOutputGeneration = null
        focusLossReported = true
        onInterrupted()
    }

    private fun reportError() {
        if (reportedErrorGeneration == generation) return
        reportedErrorGeneration = generation
        onError()
    }

    fun resetRoomClock() {
        timing.resetClock()
    }

    private fun clearTiming() {
        nudgeJob?.cancel()
        nudgeJob = null
        armedPlayback = null
        committedOutputGeneration = null
        timing.cancel()
    }

    fun ready(id: String): Boolean = mediaId == id && player.playbackState == Player.STATE_READY && player.playerError == null

    private fun handleRefill() {
        val refilled = onRefilled ?: return
        val id = activeSource ?: return
        if (stalls.awaitingRefill && player.playbackState == Player.STATE_READY && player.playWhenReady) {
            stalls.resetPlaybackTransition()
            if (!resumeUnseekableLocally || seekable) {
                player.pause()
                refilled(id)
            }
        }
        // 让 Media3 按断流阈值继续蓄水，并在新计划到达前静音旧进度
        applyOutputVolume()
    }

    fun muteForSleep(muted: Boolean) {
        sleepMuted = muted
        applyOutputVolume()
        publish()
    }

    private fun applyOutputVolume() {
        val volume = if (sleepMuted || (onRefilled != null && stalls.awaitingRefill)) 0f else 1f
        if (player.volume != volume) player.volume = volume
    }

    suspend fun prepare(id: String, url: HttpUrl, bearer: String, mime: String, positionMs: Long): Boolean =
        prepareSource(id, url.toString(), calls.sourceFactory(bearer), mime, positionMs)

    suspend fun prepareFile(id: String, file: File, mime: String, positionMs: Long): Boolean {
        if (!file.isFile || file.length() <= 0) return false
        return prepareSource(id, Uri.fromFile(file).toString(), localSources, mime, positionMs)
    }

    private suspend fun prepareSource(id: String, uri: String, sourceFactory: DataSource.Factory, mime: String, positionMs: Long): Boolean {
        val ticket = ++generation
        clearTiming()
        stalls.resetPlaybackTransition()
        preparing = true
        try {
            player.pause()
            activeSource = id
            if (mediaId == id && player.currentMediaItem?.localConfiguration?.uri?.toString() == uri &&
                player.playerError == null && player.playbackState != Player.STATE_IDLE) {
                if (prerollOutputUsed) resetPrerollOutput(positionMs) else seekToPosition(positionMs, precise = true)
            } else {
                prerollOutputUsed = false
                reportedAudioFormat = null
                val item = MediaItem.Builder().setMediaId(id).setUri(uri).setMimeType(mime).build()
                calls.replaceLoading {
                    val source = ProgressiveMediaSource.Factory(sourceFactory, PlaybackExtractorsFactory()).createMediaSource(item)
                    player.setMediaSource(source, positionMs)
                    player.prepare()
                }
            }
            val prepared = withTimeoutOrNull(PREPARE_TIMEOUT_MS) { awaitReady(id, ticket, positionMs) } == true
            if (!prepared) NPLogger.w(LOG_TAG, "source prepare rejected expectedGeneration=$ticket " +
                "playerErrorCode=${player.playerError?.errorCode} ${diagnostics()}")
            return prepared
        } finally {
            if (generation == ticket) preparing = false
        }
    }

    suspend fun arm(action: LanAction, nudgeMs: Int): Boolean {
        if (action.type != "PLAY" || !action.trackTimeSeconds.isFinite()) return false
        val id = mediaId ?: return false
        val ticket = ++generation
        clearTiming()
        stalls.resetPlaybackTransition()
        player.pause()
        val positionMs = clampLanMediaPosition((action.trackTimeSeconds * 1000).roundToLong(), actualDurationMs())
        try {
            if (prerollOutputUsed) resetPrerollOutput(positionMs)
            if (!seekToPosition(positionMs, precise = true, retainBuffer = true)) return armFailed(ticket, "seek")
            if (withTimeoutOrNull(PREPARE_TIMEOUT_MS) { awaitReady(id, ticket, armOutput = true) } != true) {
                return armFailed(ticket, if (ready(id)) "output-bind" else "media-ready")
            }
            prerollOutputUsed = true
            startPlayer()
            val ready = withTimeoutOrNull(OUTPUT_ARM_TIMEOUT_MS) {
                while (generation == ticket && mediaId == id && player.playerError == null && player.playWhenReady &&
                    player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && timing.hardware.prerollValid(ticket)) {
                    if (player.isPlaying && timing.hardware.prerollReady(ticket, now().toDouble())) return@withTimeoutOrNull true
                    delay(READY_POLL_MS)
                }
                false
            } == true
            if (!ready) return armFailed(ticket, "output-clock")
            val anchor = timing.hardware.freezePrerollMediaAnchor(ticket, positionMs)
                ?: return armFailed(ticket, "media-anchor")
            if (actualDurationMs()?.let { anchor.firstPcmUs / 1000 >= it } == true) return armFailed(ticket, "media-anchor-range")
            armedPlayback = ArmedPlayback(ticket, id, action.audioSource, positionMs, nudgeMs, anchor)
            return true
        } catch (cancelled: CancellationException) {
            if (generation == ticket) cancelSchedule()
            throw cancelled
        }
    }

    private fun armFailed(ticket: Long, stage: String): Boolean {
        NPLogger.w(LOG_TAG, "output arm rejected stage=$stage expectedGeneration=$ticket seekable=$seekable ${diagnostics()}")
        if (generation == ticket) cancelSchedule()
        return false
    }

    suspend fun commit(action: LanAction, deadlineMs: Double, offsetMs: Double, nudgeMs: Int): Boolean {
        val armed = armedPlayback ?: return false
        if (!action.trackTimeSeconds.isFinite()) { cancelSchedule(); return false }
        val ticket = armed.generation
        val positionMs = clampLanMediaPosition((action.trackTimeSeconds * 1000).roundToLong(), actualDurationMs())
        val start = armed.mediaAnchor.schedule(deadlineMs, offsetMs, nudgeMs, now().toDouble())
        val localDeadline = start?.originMs ?: Double.NaN
        if (action.type != "PLAY" || generation != ticket || mediaId != armed.mediaId ||
            action.audioSource != armed.source || positionMs != armed.positionMs || nudgeMs != armed.nudgeMs ||
            !offsetMs.isFinite() || !localDeadline.isFinite() || !ready(armed.mediaId) || !player.playWhenReady ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            timing.hardware.notePrerollRejection("commit-engine-state generation=$generation armed=$ticket mediaMatches=${mediaId == armed.mediaId} " +
                "position=$positionMs expected=${armed.positionMs} nudge=$nudgeMs expectedNudge=${armed.nudgeMs} " +
                "ready=${ready(armed.mediaId)} playWhenReady=${player.playWhenReady} suppression=${player.playbackSuppressionReason}")
            if (generation == ticket) cancelSchedule()
            return false
        }
        try {
            while (!timing.hardware.requestPrerollCommit(ticket, localDeadline, now().toDouble())) {
                if (generation != ticket || mediaId != armed.mediaId || player.playerError != null ||
                    !player.playWhenReady || !timing.hardware.prerollValid(ticket) || localDeadline - now() < 100) {
                    if (generation == ticket) cancelSchedule()
                    return false
                }
                delay(READY_POLL_MS)
            }
            armed.commitAuthorized = true
            currentNudgeMs = nudgeMs
            timing.arm(ticket, LanMedia3StartPlan(localDeadline.roundToLong(), positionMs), offsetMs, nudgeMs, preserveOutput = true)
            val firstMusicDeadline = checkNotNull(start).firstMusicMs
            while (now() < firstMusicDeadline) {
                if (generation != ticket || mediaId != armed.mediaId || player.playerError != null ||
                    !player.playWhenReady || !timing.hardware.prerollValid(ticket)) {
                    if (generation == ticket) cancelSchedule()
                    return false
                }
                delay(minOf(READY_POLL_MS, (firstMusicDeadline - now()).toLong().coerceAtLeast(1)))
            }
            val accepted = generation == ticket && ready(armed.mediaId) &&
                timing.hardware.prerollAudible(ticket, now())
            if (accepted) {
                committedOutputGeneration = ticket
                timing.hardware.enableLiveNudge(ticket, nudgeMs)
            }
            if (!accepted && generation == ticket) cancelSchedule()
            return accepted
        } catch (cancelled: CancellationException) {
            if (generation == ticket) cancelSchedule()
            throw cancelled
        }
    }

    suspend fun schedule(action: LanAction, deadlineMs: Double, offsetMs: Double, nudgeMs: Int): Boolean {
        val id = mediaId ?: return false
        val wasPreroll = timing.hardware.plan?.preroll == true
        val ticket = ++generation
        clearTiming()
        stalls.resetPlaybackTransition()
        if (action.type == "PAUSE") {
            val targetMs = (deadlineMs - offsetMs - nudgeMs).roundToLong()
            delay((targetMs - now()).coerceAtLeast(0L))
            if (ticket != generation || mediaId != id) return false
            player.pause()
            seekToPosition((action.trackTimeSeconds * 1000).roundToLong())
            return true
        }
        if (action.type != "PLAY") return false
        player.pause()
        if (prerollOutputUsed) resetPrerollOutput((action.trackTimeSeconds * 1000).roundToLong())
        val loadDeadlineMs = now() + PREPARE_TIMEOUT_MS
        var missedDeadline = false
        while (generation == ticket && mediaId == id && player.playerError == null && now() < loadDeadlineMs) {
            val plan = planLanMedia3Start(now(), deadlineMs, offsetMs, nudgeMs, action.trackTimeSeconds, actualDurationMs())
                ?: return finishMissedTail()
            // 原计划过期后继续接收同一段，等缓存覆盖房间的新位置再定位
            if (missedDeadline && !bufferCoversStart(plan.positionMs)) {
                delay(READY_POLL_MS)
                continue
            }
            if (!seekToPosition(plan.positionMs, precise = wasPreroll)) {
                onSeekUnavailable()
                return false
            }
            if (withTimeoutOrNull(loadDeadlineMs - now()) { awaitReady(id, ticket) } != true) {
                if (generation == ticket) NPLogger.w(LOG_TAG, "scheduled start rejected: media not ready expectedGeneration=$ticket ${diagnostics()}")
                return false
            }
            if (now() <= plan.deadlineMs) return playAtDeadline(id, ticket, plan, offsetMs, nudgeMs)
            missedDeadline = true
        }
        return false
    }

    private fun bufferCoversStart(positionMs: Long): Boolean {
        val endMs = (positionMs + LanSchedule.START_BUFFER_MS).coerceAtMost(actualDurationMs() ?: Long.MAX_VALUE)
        return player.bufferedPosition >= endMs || abs(positionMs - player.currentPosition) <= SEEK_TOLERANCE_MS
    }

    private suspend fun playAtDeadline(id: String, ticket: Long, plan: LanMedia3StartPlan, offsetMs: Double, nudgeMs: Int): Boolean {
        currentNudgeMs = nudgeMs
        timing.arm(ticket, plan, offsetMs, nudgeMs)
        startPlayer()
        // 输出线程已接收计划，房间在约定时刻才收到播放完成回报
        try {
            delay((plan.deadlineMs - now()).coerceAtLeast(0L))
        } catch (cancelled: CancellationException) {
            if (generation == ticket) cancelSchedule()
            throw cancelled
        }
        if (generation != ticket || mediaId != id) return false
        if (ready(id) && player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) return true
        cancelSchedule()
        return false
    }

    private fun finishMissedTail(): Boolean {
        player.pause()
        actualDurationMs()?.let(::seekToPosition)
        onEnded()
        return true
    }

    private suspend fun awaitReady(id: String, ticket: Long, requestedMs: Long? = null, armOutput: Boolean = false): Boolean {
        var adjustedEndSeek = false
        while (generation == ticket && player.playerError == null && mediaId == id) {
            if (!adjustedEndSeek && requestedMs != null && requestedMs > clampLanMediaPosition(requestedMs, actualDurationMs())) {
                adjustedEndSeek = true
                seekToPosition(requestedMs)
            }
            if (ready(id) && (!armOutput || timing.hardware.armPreroll(ticket))) return true
            delay(READY_POLL_MS)
        }
        return false
    }

    private fun resetPrerollOutput(positionMs: Long) {
        prerollOutputUsed = false
        // Media3 会忽略同一毫秒的 seek，重新准备才能清掉上轮静音前缀
        calls.replaceLoading {
            player.stop()
            player.seekTo(positionMs)
            player.prepare()
        }
    }

    fun seek(positionMs: Long): Boolean {
        val target = clampLanMediaPosition(positionMs, actualDurationMs())
        if (seekUnavailable(target)) return false
        val wasPreroll = timing.hardware.plan?.preroll == true
        clearTiming()
        generation++
        if (prerollOutputUsed) {
            val resume = player.playWhenReady
            player.pause()
            resetPrerollOutput(target)
            if (resume) {
                timing.hardware.arm(generation, now())
                startPlayer()
            }
            return true
        }
        if (player.playWhenReady) timing.hardware.arm(generation, now())
        return seekToPosition(target, precise = wasPreroll)
    }

    private fun seekUnavailable(target: Long): Boolean =
        target > 0 && player.playbackState == Player.STATE_READY && !seekable

    private fun seekToPosition(positionMs: Long, precise: Boolean = false, retainBuffer: Boolean = false): Boolean {
        val target = clampLanMediaPosition(positionMs, actualDurationMs())
        if (seekUnavailable(target)) return false
        val current = player.currentPosition
        if (!precise && abs(current - target) <= SEEK_TOLERANCE_MS && player.playbackState != Player.STATE_ENDED) return true
        stalls.resetPlaybackTransition()
        val retained = retainBuffer && target >= current - LAN_NUDGE_BACK_BUFFER_MS && target <= player.bufferedPosition
        if (!retained && (target > player.bufferedPosition || target < current - SEEK_TOLERANCE_MS)) {
            calls.replaceLoading { player.seekTo(target) }
        } else player.seekTo(target)
        return true
    }

    fun changeNudge(value: Int) {
        if (timing.hardware.plan?.preroll == true && liveNudgeSupported) {
            nudgeJob?.cancel()
            val ticket = generation
            val id = mediaId ?: return
            nudgeJob = scope.launch {
                delay(NUDGE_SETTLE_MS)
                val accepted = withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
                    while (generation == ticket && mediaId == id && player.playWhenReady && player.playerError == null &&
                        player.playbackState != Player.STATE_ENDED && timing.hardware.prerollValid(ticket)) {
                        if (liveNudgeSupported && timing.hardware.requestLiveNudge(ticket, value, now().toDouble())) {
                            currentNudgeMs = value
                            timing.liveNudgeRequested(value)
                            return@withTimeoutOrNull true
                        }
                        delay(READY_POLL_MS)
                    }
                    false
                } == true
                if (!accepted && generation == ticket && mediaId == id && player.playWhenReady &&
                    player.playbackState != Player.STATE_ENDED && player.playerError == null &&
                    !timing.hardware.prerollPausedByPlayer(ticket)) {
                    reportError()
                }
            }
            return
        }
        if (timing.hardware.plan?.preroll == true) return
        nudgeJob?.cancel()
        if (!player.playWhenReady || value == currentNudgeMs) return
        val id = mediaId ?: return
        val ticket = generation
        nudgeJob = scope.launch {
            // 连点只定位最终补偿值，缓冲期间也保留最后一次输入
            delay(NUDGE_SETTLE_MS)
            withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
                while (generation == ticket && mediaId == id && player.playWhenReady && player.playerError == null) {
                    if (player.playbackState == Player.STATE_ENDED) return@withTimeoutOrNull
                    if (!ready(id)) { delay(READY_POLL_MS); continue }
                    val target = timing.positionForNudge(now(), value) ?: return@withTimeoutOrNull
                    if (seekToPosition(target, precise = true, retainBuffer = true)) {
                        currentNudgeMs = value
                        timing.movedByNudge(value)
                        timing.resumeOutput(++generation, now())
                    } else onSeekUnavailable()
                    return@withTimeoutOrNull
                }
            }
        }
    }

    fun cancelSchedule() {
        generation++
        clearTiming()
        preparing = false
        stalls.resetPlaybackTransition()
        player.pause()
    }

    fun invalidate() {
        cancelSchedule()
        activeSource = null
        reportedAudioFormat = null
        prerollOutputUsed = false
        calls.replaceLoading {
            player.stop()
            player.clearMediaItems()
        }
    }

    fun play() {
        clearTiming()
        if (prerollOutputUsed) resetPrerollOutput(player.currentPosition)
        timing.hardware.arm(++generation, now())
        startPlayer()
    }

    private fun startPlayer() {
        holdMixedPlaybackFocus()
        player.play()
    }

    /** 播放器自己管焦点时不能再替它申请，否则会把自己挤掉，被当成房间中断 */
    private fun holdMixedPlaybackFocus() {
        if (handlesAudioFocus) return
        holdFocus(if (player.isPlaying) 1 else 0) { request -> Handler(player.playbackLooper).post(request) }
    }

    fun setHandlesAudioFocus(handle: Boolean) {
        if (handle == handlesAudioFocus) return
        handlesAudioFocus = handle
        player.setAudioAttributes(AudioAttributes.DEFAULT, handle)
        if (player.playWhenReady) holdMixedPlaybackFocus()
    }

    fun release() {
        scope.cancel()
        generation++
        clearTiming()
        activeSource = null
        calls.replaceLoading { player.stop() }
        player.release()
        http.dispatcher.cancelAll()
        http.connectionPool.evictAll()
    }

    fun diagnostics(): String = "[media3 state=${player.playbackState} playWhenReady=${player.playWhenReady} " +
        "generation=$generation preparing=$preparing prerollUsed=$prerollOutputUsed " +
        "armedGeneration=${armedPlayback?.generation} armedRequestMs=${armedPlayback?.positionMs} " +
        "playing=${player.isPlaying} positionMs=${player.currentPosition} bufferedMs=${player.totalBufferedDuration} " +
        "outputTiming=${timing.hardware.status} phaseErrorMs=${timing.errorMs} speed=${player.playbackParameters.speed} " +
        "${timing.hardware.prerollDiagnostics()} " +
        "rebuffers=${stalls.rebuffers} underruns=${stalls.underruns}]"

    private fun publish() {
        if (activeSource == null) return
        player.audioFormat?.takeIf { it != reportedAudioFormat }?.let {
            reportedAudioFormat = it
            onFormat(it)
        }
        val playbackRequested = player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED
        onState(LanAudioState(playing = playing && !sleepMuted, positionSeconds = positionSeconds,
            durationSeconds = (actualDurationMs() ?: 0) / 1000.0), player.playbackState, playbackRequested && !sleepMuted)
    }

    private fun actualDurationMs(): Long? = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }

    private fun now(): Long = SystemClock.elapsedRealtime()

    companion object {
        private const val LOG_TAG = "NERI-LanAudio"
        private const val PREPARE_TIMEOUT_MS = 20_000L
        private const val OUTPUT_ARM_TIMEOUT_MS = 5_000L
        private const val READY_POLL_MS = 20L
        private const val PLAYER_EVENTS_TIMEOUT_MS = 1_000L
        private const val NUDGE_SETTLE_MS = 150L
        private const val SEEK_TOLERANCE_MS = 20L
    }
}
