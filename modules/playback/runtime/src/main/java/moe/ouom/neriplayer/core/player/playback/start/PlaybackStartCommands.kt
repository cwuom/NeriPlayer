@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.playback.start

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.LocalPlaylistPlaybackSource
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.host.withSavedInfo
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.PlaybackQueueNavigation
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.source.toSongItem
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.state.PlayerEventChannels
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliPartSong
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem

internal class PlaybackStartCommands(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val statePersistence: PlayerStatePersistence,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val queueSessionBindings: PlayerQueueSessionBindings,
    private val heartbeat: PlaybackHeartbeat,
    private val songPlaybackStart: SongPlaybackStart,
    private val queueNavigation: PlaybackQueueNavigation,
    private val eventChannels: PlayerEventChannels,
    private val lifecycle: PlaybackLifecyclePort,
    private val commandGuard: PlaybackCommandGuardPort
) {
    private val currentPlaylist get() = queueStore.snapshot().playlist
    private val currentIndex get() = queueStore.snapshot().currentIndex
    private val playbackPositionFlow get() = playbackStatus.positionMs
    private val initialized get() = engine.initialized

    /**
     * 返回有没有真的放起来，放起来了就一定发过 PLAY_PLAYLIST。房间不让换歌、交给了别的设备、要先确认音量时都没有
     *
     * [onStarting] 在换队列之前调用，[onStarted] 在新队列已经换上、放起来以后调用。要先确认音量时，两个都等用户确认了才调用。没给 [onStarting] 的，由 [PlaybackStartWatch] 看有没有页面在等
     * [continueFromMs] 表示接着听一份已有的队列：从这个位置开始，并保留给出的顺序
     * [keepOrder] 只保留给出的顺序，开着随机播放也不打乱，从哪里开始照常
     */
    fun playPlaylistImpl(
        songs: List<SongItem>,
        startIndex: Int,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        bypassLoudVolumeWarning: Boolean = false,
        localPlaylistId: Long? = null,
        continueFromMs: Long? = null,
        keepOrder: Boolean = continueFromMs != null,
        onStarting: () -> Unit = PlaybackStartWatch.take() ?: {},
        onStarted: () -> Unit = {},
        opening: PlaybackDislikes.Opening? = PlaybackDislikes.installed?.takeOpening()
    ): Boolean {
        eventChannels.noteControl(commandSource)
        lifecycle.ensureInitialized()
        if (!playerReadyForCommand()) return false
        if (songs.isEmpty()) {
            NPLogger.w("NERI-Player", "playPlaylist called with EMPTY list")
            return false
        }
        if (LanPlaybackBinding.playlist(songs, startIndex.coerceIn(0, songs.lastIndex), commandSource)) return false
        val targetSong = songs.getOrNull(startIndex.coerceIn(0, songs.lastIndex)) ?: songs.first()
        if (commandGuard.shouldBlockLocalRoomControl(commandSource) ||
            commandGuard.shouldBlockLocalSongSwitch(targetSong, commandSource)
        ) {
            return false
        }
        if (commandGuard.requestUsbExclusiveLoudPlaybackConfirmation(
                commandSource = commandSource,
                bypassWarning = bypassLoudVolumeWarning,
                continuePlayback = {
                    playPlaylistImpl(
                        songs = songs,
                        startIndex = startIndex,
                        commandSource = commandSource,
                        bypassLoudVolumeWarning = true,
                        localPlaylistId = localPlaylistId,
                        continueFromMs = continueFromMs,
                        keepOrder = keepOrder,
                        onStarting = onStarting,
                        onStarted = onStarted,
                        opening = opening
                    )
                }
            )
        ) {
            return false
        }
        NPLogger.d(
            "NERI-PlayerManager",
            "playPlaylist: size=${songs.size}, requestedStart=$startIndex, resolvedStart=${startIndex.coerceIn(0, songs.lastIndex)}, source=$commandSource, target=${targetSong.name}/${targetSong.id}, stack=[${debugStackHint()}]"
        )
        onStarting()
        playbackResume.allowAutoResumeForSession()
        playbackAttempt.resetPlayFailures()
        nowPlaying.bindLocalPlaylistSource(localPlaylistId?.let { playlistId ->
            LocalPlaylistPlaybackSource(playlistId, songs)
        })
        playbackProgressOwner.persistBeforePlaying(targetSong)
        // 必须在换队列之前：要拿旧队列判断是不是换了歌单，换了就退出心动模式
        heartbeat.onQueueReplacing(songs, commandSource)
        PlaybackDislikes.installed?.onStarting(targetSong, opening)
        queueNavigation.publishShuffledCurrentSong(
            queueSessionBindings.startPlaylist(songs, startIndex, commandSource, keepOrder = keepOrder)
        )

        songPlaybackStart.playAtIndex(
            currentIndex,
            resumePositionMs = continueFromMs ?: 0L,
            commandSource = commandSource,
            allowRememberedLongFormPosition = commandSource == PlaybackCommandSource.LOCAL && continueFromMs == null
        )
        eventChannels.emitPlaybackCommand(
            type = "PLAY_PLAYLIST",
            source = commandSource,
            queue = currentPlaylist.toList(),
            currentIndex = currentIndex,
            positionMs = playbackPositionFlow.value
        )
        statePersistence.scheduleStatePersist()
        onStarted()
        return true
    }

    fun playBiliVideoPartsImpl(
        videoInfo: VideoBasicInfo,
        startIndex: Int,
        coverUrl: String
    ) {
        lifecycle.ensureInitialized()
        if (!playerReadyForCommand()) return
        val songs = videoInfo.pages.map { page -> buildBiliPartSong(page, videoInfo, coverUrl) }.withSavedInfo()
        NPLogger.d(
            "NERI-PlayerManager",
            "playBiliVideoParts: bvid=${videoInfo.bvid}, pages=${songs.size}, requestedStart=$startIndex, title=${videoInfo.title}"
        )
        playPlaylistImpl(songs, startIndex)
    }

    fun playBiliVideoAsAudioImpl(videos: List<BiliVideoItem>, startIndex: Int) {
        lifecycle.ensureInitialized()
        if (!playerReadyForCommand()) return
        if (videos.isEmpty()) {
            NPLogger.w("NERI-Player", "playBiliVideoAsAudio called with EMPTY list")
            return
        }
        val songs = videos.map { it.toSongItem() }.withSavedInfo()
        playPlaylistImpl(songs, startIndex)
    }

    /** 播放器初始化失败或回滚后仍未就绪时，点击只记日志，不能在主线程抛异常让应用崩溃 */
    private fun playerReadyForCommand(): Boolean {
        if (initialized) return true
        NPLogger.w("NERI-Player", "playback command ignored: player is not initialized")
        return false
    }

    fun playFromQueueImpl(
        index: Int,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        bypassLoudVolumeWarning: Boolean = false
    ) {
        lifecycle.ensureInitialized()
        if (!playerReadyForCommand()) return
        if (index !in currentPlaylist.indices) {
            NPLogger.w("NERI-Player", "playFromQueue ignored: index=$index, queueSize=${currentPlaylist.size}")
            return
        }
        val targetSong = currentPlaylist[index]
        if (LanPlaybackBinding.playlist(currentPlaylist, index, commandSource, fromCurrentQueue = true)) return
        NPLogger.d(
            "NERI-PlayerManager",
            "playFromQueue(): index=$index, source=$commandSource, currentIndex=$currentIndex, queueSize=${currentPlaylist.size}, target=${targetSong.name}/${targetSong.id}, stack=[${debugStackHint()}]"
        )
        if (commandGuard.shouldBlockLocalRoomControl(commandSource) ||
            commandGuard.shouldBlockLocalSongSwitch(targetSong, commandSource)
        ) {
            return
        }
        if (commandGuard.requestUsbExclusiveLoudPlaybackConfirmation(
                commandSource = commandSource,
                bypassWarning = bypassLoudVolumeWarning,
                continuePlayback = {
                    playFromQueueImpl(
                        index = index,
                        commandSource = commandSource,
                        bypassLoudVolumeWarning = true
                    )
                }
            )
        ) {
            return
        }

        playbackProgressOwner.persistBeforePlaying(targetSong)
        queueStore.select(index)
        songPlaybackStart.playAtIndex(index, commandSource = commandSource)
        eventChannels.emitPlaybackCommand(
            type = "PLAY_FROM_QUEUE",
            source = commandSource,
            queue = currentPlaylist.toList(),
            currentIndex = currentIndex,
            positionMs = playbackPositionFlow.value
        )
    }
}

internal interface PlaybackCommandGuardPort {
    fun shouldBlockLocalRoomControl(commandSource: PlaybackCommandSource): Boolean
    fun shouldBlockLocalSongSwitch(song: SongItem, commandSource: PlaybackCommandSource): Boolean
    fun requestUsbExclusiveLoudPlaybackConfirmation(
        commandSource: PlaybackCommandSource,
        bypassWarning: Boolean,
        continuePlayback: () -> Unit
    ): Boolean
}

internal fun PlayerEventChannels.emitPlaybackCommand(
    type: String,
    source: PlaybackCommandSource,
    queue: List<SongItem>? = null,
    currentIndex: Int? = null,
    positionMs: Long? = null,
    shouldPlay: Boolean? = null,
    repeatMode: Int? = null,
    shuffleEnabled: Boolean? = null,
    force: Boolean = false
) {
    if (source != PlaybackCommandSource.LOCAL) return
    tryEmitPlaybackCommand(
        PlaybackCommand(
            type = type,
            source = source,
            queue = queue,
            currentIndex = currentIndex,
            positionMs = positionMs,
            shouldPlay = shouldPlay,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            force = force
        )
    )
}
