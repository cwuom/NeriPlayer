package moe.ouom.neriplayer.core.mod

import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModLyrics
import moe.ouom.neriplayer.mod.broker.ModPlayer
import moe.ouom.neriplayer.mod.broker.ModPlayerState
import moe.ouom.neriplayer.mod.broker.ModQueue
import moe.ouom.neriplayer.mod.broker.ModRepeat

/**
 * 模组操作播放器的入口。播放器只允许在主线程操作
 *
 * 走的都是用户点按钮的那条路，一起听房间和独占模式的限制同样有效
 */
internal object PlayerModPlayer : ModPlayer {
    override fun upcoming(): List<SongItem> {
        val song = PlayerManager.currentSongFlow.value?.takeIf { PlayerManager.playWhenReadyFlow.value } ?: return emptyList()
        return listOfNotNull(song, PlayerScriptPort.songBeside(song, 1))
    }

    override suspend fun state(): ModPlayerState = stateOf(
        PlayerManager.currentSongFlow.value, PlayerManager.isPlayingFlow.value, PlayerManager.playbackPositionFlow.value
    )

    fun stateOf(song: SongItem?, playing: Boolean, positionMs: Long) = ModPlayerState(
        song = song,
        playing = playing,
        positionMs = positionMs,
        durationMs = resolveDuration(PlayerManager.playbackDurationFlow.value, song),
        repeat = repeatOf(PlayerManager.repeatModeFlow.value),
        shuffle = PlayerManager.shuffleModeFlow.value,
        speed = PlayerManager.playbackSoundStateFlow.value.speed,
        // 换歌时上一首的音频信息还在，要等新的地址到了才是这一首的
        limit = PlayerManager.currentPlaybackAudioInfoFlow.value?.limit?.takeIf { PlayerManager.currentMediaUrlFlow.value != null }
    )

    override suspend fun queue(): ModQueue = withContext(Dispatchers.Main) {
        val songs = PlayerManager.currentQueueFlow.value
        ModQueue(songs, PlayerScriptPort.queueIndex.takeIf(songs.indices::contains) ?: -1)
    }

    override suspend fun lyrics(): ModLyrics? = PlayerManager.currentSongFlow.value?.let { song ->
        val (lyric, translated, romanized) = PlayerScriptPort.lyricTexts(song).map { it.ifEmpty { null } }
        ModLyrics(lyric, translated, romanized)
    }

    override suspend fun play() = onMain { PlayerManager.play() }
    override suspend fun pause() = onMain { PlayerManager.pause() }
    override suspend fun toggle() = onMain { PlayerManager.togglePlayPause() }
    override suspend fun next() = onMain { PlayerManager.next() }
    override suspend fun previous() = onMain { PlayerManager.previous() }
    override suspend fun seekTo(positionMs: Long) = onMain { PlayerManager.seekTo(positionMs) }
    override suspend fun setRepeat(mode: ModRepeat) = onMain { PlayerScriptPort.setRepeatMode(modeOf(mode)) }
    override suspend fun setShuffle(enabled: Boolean) = onMain { PlayerManager.setShuffle(enabled) }
    override suspend fun setSpeed(speed: Float) = onMain { PlayerManager.setPlaybackSpeed(speed) }
    override suspend fun playSongs(songs: List<SongItem>, index: Int) = onMain { start(songs, index) }
    override suspend fun skipTo(index: Int) = onMain { PlayerManager.playFromQueue(index) }

    /** 排在下一首的要倒着加，最后加的那首离正在播放的最近 */
    override suspend fun enqueue(songs: List<SongItem>, next: Boolean): Int = withContext(Dispatchers.Main) {
        if (PlayerManager.currentQueueFlow.value.isEmpty()) {
            start(songs, 0)
            return@withContext if (PlayerScriptPort.queueIsRemote) songs.size else PlayerManager.currentQueueFlow.value.size
        }
        if (next) songs.asReversed().count { put(it, PlayerManager::addToQueueNext) }
        else songs.count { put(it, PlayerManager::addToQueueEnd) }
    }

    /** 房间不让改队列时，加歌的方法什么也不做也不报错，只能看队列变了没有。别的设备上的队列要过一会儿才变 */
    private fun put(song: SongItem, add: (SongItem) -> Unit): Boolean {
        val before = PlayerManager.currentQueueFlow.value
        add(song)
        return PlayerScriptPort.queueIsRemote || PlayerManager.currentQueueFlow.value !== before
    }

    val started = StartedQueue()

    private fun start(songs: List<SongItem>, index: Int) = PlayerScriptPort.startQueue(songs, index) { started.mark(songs) }

    private suspend inline fun onMain(crossinline action: () -> Unit) = withContext(Dispatchers.Main) { action() }
}

/** 还没读到真正时长时，用歌曲信息里写的 */
internal fun resolveDuration(playing: Long, song: SongItem?): Long =
    if (playing > 0L) playing else song?.durationMs ?: 0L

private val repeatModes = mapOf(
    Player.REPEAT_MODE_OFF to ModRepeat.Off, Player.REPEAT_MODE_ALL to ModRepeat.All, Player.REPEAT_MODE_ONE to ModRepeat.One
)

internal fun repeatOf(mode: Int): ModRepeat = repeatModes[mode] ?: ModRepeat.Off

internal fun modeOf(repeat: ModRepeat): Int = repeatModes.entries.first { it.value == repeat }.key
