@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.persistence

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.media3.common.Player
import com.google.gson.Gson
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.STATE_PERSIST_DEBOUNCE_MS
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlaybackStatePersistClock
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.ltw.playback.ListenTogetherRestoredPlaybackAction
import moe.ouom.neriplayer.data.ltw.playback.resolveListenTogetherRestoredPlaybackAction
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.RestoredPlaybackState
import moe.ouom.neriplayer.data.model.playback.storage.PlayerLocalPlaybackResolution
import moe.ouom.neriplayer.data.settings.playback.sanitized
import java.lang.ref.WeakReference

internal typealias PlaybackStatePersistRequest =
    PlaybackStatePersistenceCoordinator.Request<PlaybackStatePersistenceSnapshot>

internal class PlayerStatePersistence(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val queueSessionBindings: PlayerQueueSessionBindings,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playerPreferences: PlayerPreferencesOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val statePersistClock: PlaybackStatePersistClock,
    private val statePersistenceWriter: PlaybackStateWriter,
    private val statePersistenceCoordinator: PlaybackStatePersistenceCoordinator<PlaybackStatePersistenceSnapshot>,
    private val heartbeat: PlaybackHeartbeat,
    private val listenTogetherStreams: ListenTogetherStreams,
    private val downloads: () -> PlayerDownloadAccess,
    private val gson: Gson,
    private val port: PlayerStatePersistencePort
) {
    fun shouldResumePlaybackSnapshot(): Boolean = playbackResume.resumeRequested || playbackAttempt.isPlayJobActive()

    @Volatile
    private var scheduleOverrideForTest: ((Long, Boolean, Long) -> Unit)? = null

    @VisibleForTesting
    fun replaceScheduleForTest(schedule: ((Long, Boolean, Long) -> Unit)?): ((Long, Boolean, Long) -> Unit)? =
        scheduleOverrideForTest.also { scheduleOverrideForTest = schedule }

    @Volatile
    private var lanSourceCheck: Pair<WeakReference<List<SongItem>>, Boolean>? = null

    private fun containsLanSource(songs: List<SongItem>): Boolean {
        // 选歌复用队列持有的列表，编辑或替换队列会发布新列表
        val cached = lanSourceCheck
        if (cached != null && cached.first.get() === songs) return cached.second
        val containsLan = songs.any { it.sourceStableKey?.startsWith("lan-session:") == true }
        lanSourceCheck = WeakReference(songs) to containsLan
        return containsLan
    }

    internal fun prepareStatePersist(
        positionMs: Long = playbackStatus.positionMs.value.coerceAtLeast(0L),
        shouldResumePlayback: Boolean = queueStore.snapshot().playlist.isNotEmpty() && shouldResumePlaybackSnapshot()
    ): PlaybackStatePersistRequest? = if (LanPlaybackBinding.guestPlayback != null || LanPlaybackBinding.pendingQueueEdits ||
        containsLanSource(queueStore.snapshot().playlist)) null
    else statePersistenceCoordinator.prepare { captureStateSnapshot(positionMs, shouldResumePlayback) }

    /** 采集当前要落盘的播放现场；只读，不经过去抖和代际校验 */
    internal fun captureStateSnapshot(
        positionMs: Long = playbackStatus.positionMs.value.coerceAtLeast(0L),
        shouldResumePlayback: Boolean
    ): PlaybackStatePersistenceSnapshot {
        val session = queueStore.sessionSnapshot()
        return PlaybackStatePersistenceSnapshot(
            session = session,
            playback = PersistedPlaybackState(
                index = session.queue.currentIndex,
                mediaUrl = currentMedia.mediaUrl.value.takeUnless { listenTogetherStreams.isCurrentListenTogetherFallbackMediaUrl() },
                positionMs = if (playerPreferences.behavior.keepLastPlaybackProgressEnabled) {
                    positionMs.coerceAtLeast(0L)
                } else {
                    0L
                },
                shouldResumePlayback = shouldResumePlayback && !playbackResume.autoResumeSuppressedForSession,
                repeatMode = if (playerPreferences.behavior.keepPlaybackModeStateEnabled) {
                    nowPlaying.repeatModeSetting
                } else {
                    Player.REPEAT_MODE_OFF
                },
                // 心动模式是用户显式功能开关，不是循环/随机那种瞬态播放模式，
                // 因此不受 keepPlaybackModeStateEnabled 管，照样落盘；恢复侧见 applyRestoredStateSnapshot。
                heartbeatMode = HeartbeatMode.normalized(heartbeat.heartbeatMode),
                heartbeatInsertedKeys = heartbeat.heartbeatInsertedKeysSnapshot()
            ),
            keepShuffleMode = playerPreferences.behavior.keepPlaybackModeStateEnabled
        )
    }

    internal fun scheduleStatePersist(
        positionMs: Long = playbackStatus.positionMs.value.coerceAtLeast(0L),
        shouldResumePlayback: Boolean = queueStore.snapshot().playlist.isNotEmpty() && shouldResumePlaybackSnapshot(),
        debounceMs: Long = STATE_PERSIST_DEBOUNCE_MS
    ) {
        scheduleOverrideForTest?.let {
            it(positionMs, shouldResumePlayback, debounceMs)
            return
        }
        val request = prepareStatePersist(positionMs, shouldResumePlayback) ?: return
        statePersistenceCoordinator.schedule(runtimeSession.ioScope, request, debounceMs) { snapshot ->
            runCatchingNonCancellation { writeStateSnapshot(snapshot) }
                .onFailure { error -> NPLogger.e("PlayerManager", "Failed to persist state", error) }
        }
    }

    internal suspend fun persistStateNow(
        positionMs: Long = playbackStatus.positionMs.value.coerceAtLeast(0L),
        shouldResumePlayback: Boolean = queueStore.snapshot().playlist.isNotEmpty() && shouldResumePlaybackSnapshot(),
        reason: String
    ): Boolean {
        if (!engine.initialized) return false
        val request = prepareStatePersist(positionMs, shouldResumePlayback) ?: run {
            NPLogger.d("NERI-PlayerManager", "persistStateNow: skipped, queue belongs to a room or persistence is closed, reason=$reason")
            return false
        }
        return persistStateNow(request, reason)
    }

    internal suspend fun persistStateNow(
        request: PlaybackStatePersistRequest,
        reason: String
    ): Boolean {
        if (!engine.initialized) return false
        NPLogger.d("NERI-PlayerManager", "persistStateNow: reason=$reason")
        return persistPreparedState(request)
    }

    internal suspend fun persistStateImpl(
        positionMs: Long = playbackStatus.positionMs.value.coerceAtLeast(0L),
        shouldResumePlayback: Boolean = queueStore.snapshot().playlist.isNotEmpty() && shouldResumePlaybackSnapshot()
    ) {
        val request = prepareStatePersist(positionMs, shouldResumePlayback) ?: return
        persistPreparedState(request)
    }

    private suspend fun persistPreparedState(request: PlaybackStatePersistRequest): Boolean =
        try {
            statePersistenceCoordinator.persist(request) { writeStateSnapshot(it) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.e("PlayerManager", "Failed to persist state", error)
            false
        }

    private suspend fun writeStateSnapshot(snapshot: PlaybackStatePersistenceSnapshot) {
        withContext(Dispatchers.IO) {
            val target = statePersistenceWriter.write(
                snapshot = snapshot,
                roomStore = PlaybackQueueRoomStore(NeriUserDataDatabase.getInstance(engine.application.applicationContext)),
                legacyStore = PlaybackQueueLegacyStore(engine.stateFile, engine.playbackStateFile, gson),
                onRoomFailure = { error ->
                    NPLogger.e("NERI-PlayerManager", "Room persist or legacy cleanup failed; falling back to JSON", error)
                }
            )
            if (target != PlaybackQueuePersistTarget.NONE) {
                statePersistClock.markPersisted(SystemClock.elapsedRealtime())
            }
            NPLogger.d(
                "NERI-PlayerManager",
                "persistState: target=$target queueSize=${snapshot.queue.playlist.size}, " +
                    "index=${snapshot.playback.index}, positionMs=${snapshot.playback.positionMs}, " +
                    "shouldResume=${snapshot.playback.shouldResumePlayback}"
            )
        }
    }

    internal fun applyRestoredStateSnapshot(snapshot: RestoredPlayerStateSnapshot) {
        if (!queueSessionBindings.restore(snapshot)) {
            NPLogger.w(
                "NERI-PlayerManager",
                "restoreState: sanitized playlist became empty, originalSize=${snapshot.originalPlaylistSize}, persistedIndex=${snapshot.persistedIndex}"
            )
            port.setCurrentSongForPlayback(null)
            currentMedia.publishMediaUrl(null)
            currentMedia.publishAudioInfo(null)
            playbackStatus.publishPosition(PlaybackStatusWriter.PERSISTENCE, 0L)
            currentMedia.clearResolvedAt()
            playbackResume.clearRestored()
            playbackResume.updateResumeRequested(false)
            return
        }

        port.setCurrentSongForPlayback(queueStore.snapshot().playlist.getOrNull(queueStore.snapshot().currentIndex))
        currentMedia.publishMediaUrl(snapshot.currentMediaUrl)
        nowPlaying.updateRepeatModeSetting(snapshot.repeatMode)
        port.syncExoRepeatMode()
        nowPlaying.publishRepeatMode(nowPlaying.repeatModeSetting)
        engine.player.shuffleModeEnabled = snapshot.shuffleEnabled

        playbackResume.setRestored(snapshot.resumePositionMs, snapshot.shouldResumePlayback)
        playbackResume.updateResumeRequested(false)
        playbackStatus.publishPosition(PlaybackStatusWriter.PERSISTENCE, playbackResume.restoredResumePositionMs)
        // 放在进度等字段之后：恢复心动开关不落盘，但仍按恢复完的状态做重置
        heartbeat.restoreHeartbeatModeFromState(snapshot.heartbeatMode, snapshot.heartbeatInsertedKeys)
        currentMedia.clearResolvedAt()
        statePersistenceWriter.invalidate()
        statePersistClock.markPersisted(SystemClock.elapsedRealtime())
        NPLogger.d(
            "NERI-PlayerManager",
            "restoreState completed: queueSize=${queueStore.snapshot().playlist.size}, currentIndex=${queueStore.snapshot().currentIndex}, restoredResumePositionMs=${playbackResume.restoredResumePositionMs}, restoredShouldResumePlayback=${playbackResume.restoredShouldResume}, shuffle=${queueStore.shuffleModeFlow.value}, repeatMode=${nowPlaying.repeatModeSetting}, currentSong=${nowPlaying.currentSong.value?.name}, mediaUrlPresent=${!currentMedia.mediaUrl.value.isNullOrBlank()}"
        )
    }

    internal fun restoreState() {
        val snapshot = loadRestoredStateSnapshot(
            app = engine.application,
            stateFile = engine.stateFile,
            playbackStateFile = engine.playbackStateFile,
            keepLastPlaybackProgressEnabled = playerPreferences.behavior.keepLastPlaybackProgressEnabled,
            keepPlaybackModeStateEnabled = playerPreferences.behavior.keepPlaybackModeStateEnabled
        ) ?: return
        applyRestoredStateSnapshot(snapshot)
    }

    internal fun suppressFutureAutoResumeForCurrentSessionImpl(
        forcePersist: Boolean = false
    ) {
        port.ensureInitialized()
        if (!engine.initialized || queueStore.snapshot().playlist.isEmpty()) return
        playbackResume.suppressAutoResumeForSession()
        playbackResume.suppressRestoredAutoResume()
        val positionMs = if (engine.isPlayerInitialized()) {
            engine.player.currentPosition.coerceAtLeast(0L)
        } else {
            playbackStatus.positionMs.value.coerceAtLeast(0L)
        }
        playbackStatus.publishPosition(PlaybackStatusWriter.PERSISTENCE, positionMs)
        NPLogger.d(
            "NERI-PlayerManager",
            "suppressFutureAutoResumeForCurrentSession(): forcePersist=$forcePersist, positionMs=$positionMs, queueSize=${queueStore.snapshot().playlist.size}, currentIndex=${queueStore.snapshot().currentIndex}, currentSong=${nowPlaying.currentSong.value?.name}, stack=[${port.debugStackHint()}]"
        )
        scheduleStatePersist(positionMs = positionMs, shouldResumePlayback = false, debounceMs = 0L)
    }

    private data class RestoredPlaybackResumeCandidate(
        val restored: RestoredPlaybackState.ResumePending,
        val song: SongItem,
        val index: Int,
        val requestToken: Long
    )

    internal fun scheduleRestoredPlaybackResume(
        scope: CoroutineScope,
        onSourceUnavailable: () -> Unit = {},
        onResumed: () -> Unit
    ): Job =
        scope.launch {
            if (resumeRestoredPlaybackIfNeededImpl(onSourceUnavailable) != null) onResumed()
        }

    internal fun scheduleRestoredLocalSourceValidation(
        scope: CoroutineScope,
        onSourceUnavailable: () -> Unit
    ): Job = scope.launch(Dispatchers.Main.immediate) {
        val candidate = pendingRestoredPlaybackResume() ?: return@launch
        if (!port.isLocalSong(candidate.song) || listenTogetherGate.isActive()) return@launch
        val sourceAvailable = probeCurrentRestoredSource(candidate) ?: return@launch
        if (!sourceAvailable && !listenTogetherGate.isActive()) onSourceUnavailable()
    }

    internal suspend fun resumeRestoredPlaybackIfNeededImpl(
        onSourceUnavailable: () -> Unit = {}
    ): Long? = withContext(Dispatchers.Main.immediate) {
        port.ensureInitialized()
        val candidate = pendingRestoredPlaybackResume() ?: return@withContext null
        if (!canResumeInCurrentListenTogetherRoom(candidate.restored)) {
            NPLogger.d("NERI-PlayerManager", "resumeRestoredPlaybackIfNeeded(): left to listen together room, id=${candidate.song.id}")
            return@withContext null
        }
        val sourceAvailable = probeCurrentRestoredSource(candidate) ?: run {
            NPLogger.d("NERI-PlayerManager", "resumeRestoredPlaybackIfNeeded(): playback changed while probing source, id=${candidate.song.id}")
            return@withContext null
        }
        if (!canResumeInCurrentListenTogetherRoom(candidate.restored)) return@withContext null
        if (!sourceAvailable) {
            onSourceUnavailable()
            return@withContext null
        }
        val resumePositionMs = candidate.restored.positionMs
        NPLogger.d(
            "NERI-PlayerManager",
            "resumeRestoredPlaybackIfNeeded(): resumeIndex=${candidate.index}, positionMs=$resumePositionMs, " +
                "song=${candidate.song.name}, stack=[${port.debugStackHint()}]"
        )
        if (!playbackResume.consumeRestored(candidate.restored)) return@withContext null
        statePersistClock.markPersisted(SystemClock.elapsedRealtime())
        port.playAtIndex(candidate.index, resumePositionMs = resumePositionMs, forceStartupProtectionFade = true)
        resumePositionMs
    }

    private fun pendingRestoredPlaybackResume(): RestoredPlaybackResumeCandidate? {
        if (!engine.initialized) return null
        val restored = playbackResume.restoredSnapshot() as? RestoredPlaybackState.ResumePending ?: return null
        val index = queueStore.snapshot().currentIndex
        val song = queueStore.snapshot().playlist.getOrNull(index) ?: return null
        return RestoredPlaybackResumeCandidate(restored, song, index, playbackAttempt.requestToken)
    }

    private suspend fun probeCurrentRestoredSource(candidate: RestoredPlaybackResumeCandidate): Boolean? {
        val sourceAvailable = restoredSourceAvailable(candidate.song)
        coroutineContext.ensureActive()
        // 探测期间用户可能换歌或暂停，旧结果不能处理新的恢复请求
        if (!isCurrentRestoredPlaybackResume(candidate)) return null
        return sourceAvailable
    }

    private suspend fun restoredSourceAvailable(song: SongItem): Boolean {
        if (!port.isLocalSong(song)) return true
        return try {
            withContext(Dispatchers.IO) {
                val source = port.localMediaSourceContext(song)
                val resolution = downloads().resolvePermittedLocalPlayback(
                    engine.application, song, source?.reference, source
                )
                resolution is PlayerLocalPlaybackResolution.Playable && port.isReadableLocalMediaUri(resolution.reference)
            }.also { available ->
                if (!available) NPLogger.w(
                    "NERI-PlayerManager",
                    "resumeRestoredPlaybackIfNeeded(): keep restored local progress because media is not readable yet, song=${song.name}"
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("NERI-PlayerManager", "Restored local source probe failed: id=${song.id}", error)
            false
        }
    }

    private fun isCurrentRestoredPlaybackResume(candidate: RestoredPlaybackResumeCandidate): Boolean =
        engine.initialized && playbackResume.restoredSnapshot() === candidate.restored &&
            playbackAttempt.requestToken == candidate.requestToken && queueStore.snapshot().currentIndex == candidate.index &&
            queueStore.snapshot().playlist.getOrNull(candidate.index) == candidate.song && nowPlaying.currentSong.value == candidate.song

    private fun canResumeInCurrentListenTogetherRoom(restored: RestoredPlaybackState.ResumePending): Boolean {
        return when (resolveListenTogetherRestoredPlaybackAction(
            restoredPlaybackRequested = true,
            listenTogetherSessionActive = listenTogetherGate.isActive(),
            currentUserIsController = listenTogetherGate.isCurrentUserController()
        )) {
            ListenTogetherRestoredPlaybackAction.SKIP -> false
            ListenTogetherRestoredPlaybackAction.RESUME_LOCAL_PLAYBACK -> true
            ListenTogetherRestoredPlaybackAction.WAIT_FOR_AUTHORITATIVE_ROOM_STATE -> {
                if (playbackResume.consumeRestored(restored)) {
                    scheduleStatePersist(
                        positionMs = playbackStatus.positionMs.value.coerceAtLeast(0L),
                        shouldResumePlayback = false,
                        debounceMs = 0L
                    )
                }
                false
            }
        }
    }
}

internal interface PlayerStatePersistencePort {
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true)
    fun syncExoRepeatMode()
    fun ensureInitialized()
    fun debugStackHint(): String
    fun isLocalSong(song: SongItem): Boolean
    fun localMediaSourceContext(song: SongItem): ResolvedLocalMediaSource?
    fun isReadableLocalMediaUri(mediaUri: String?): Boolean
    fun playAtIndex(index: Int, resumePositionMs: Long, forceStartupProtectionFade: Boolean)
}
