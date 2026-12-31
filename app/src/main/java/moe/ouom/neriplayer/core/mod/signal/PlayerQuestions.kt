package moe.ouom.neriplayer.core.mod.signal

import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.mod.awaitPlaying
import moe.ouom.neriplayer.core.mod.sungLine
import moe.ouom.neriplayer.core.mod.whileAnswered
import moe.ouom.neriplayer.core.mod.whileWanted
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.mods.NowPlayingText
import moe.ouom.neriplayer.core.player.mods.PlayerModSignals
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.hook.ModOutput
import moe.ouom.neriplayer.mod.hook.ModPlayback
import moe.ouom.neriplayer.mod.manifest.ModHook

/** 播放时要问模组的两件事：队列放完了接着放什么，通知和锁屏上写什么。没有模组要管时什么也不跟 */
internal suspend fun askWhilePlaying(manager: ModManager, playback: ModPlayback): Unit = coroutineScope {
    launch { manager.whileWanted(ModHook.QueueEnding) { extendQueue(playback) } }
    launch { manager.whileAnswered(ModHook.NotificationText) { writeNowPlayingText(playback) } }
}

/** 这几样没变，就还是同一次放到结尾。名单里和后面的歌无关的变化不算 */
private data class QueueMoment(
    val song: SongItem?, val queue: List<SongItem>, val repeatMode: Int, val atEnd: Boolean, val retry: Int
)

/** 放到最后一首时就问，等放完再问会断开。每次放到结尾只问一次，用户自己加了歌或者打开循环就不用问了 */
private suspend fun extendQueue(playback: ModPlayback) {
    val dislikes = PlaybackDislikes.installed
    val emptied = EmptiedAnswers(dislikes)
    combine(
        PlayerManager.currentSongFlow.distinctUntilChangedBy { it?.stableKey() }, PlayerManager.currentQueueFlow, PlayerManager.repeatModeFlow,
        // 把后面的歌都标成不喜欢，也就放到结尾了
        dislikes?.blocked ?: flowOf(emptySet()), emptied.retries
    ) { song, queue, repeatMode, _, retry ->
        QueueMoment(song, queue, repeatMode, atEnd = PlayerScriptPort.songAhead == null, retry)
    }.distinctUntilChanged().collectLatest { (song, queue) ->
        if (song == null) return@collectLatest
        emptied.askingAt(song.stableKey())
        awaitPlaying()
        delay(ENDING_SETTLE_MILLIS)
        if (!isEnding(song, queue)) return@collectLatest
        // 和电台补歌一样，不要「不喜欢」名单里的歌，不然接上去也会被跳过，又要再问一次
        val screening = dislikes?.screen()
        val (more, held) = newSongs(queue, playback.more(song, queue.size)).partition { screening?.allows(it) != false }
        withContext(Dispatchers.Main) {
            // 换了队列而新的也在结尾时，这里可能还没来得及取消。作废的回答不能接上去，也不能算跳过
            if (!isEnding(song, queue)) return@withContext
            if (more.isEmpty()) emptied.hold(held) else if (!PlayerScriptPort.rearrangeQueue(queue, queue + more)) return@withContext
            if (screening == null) return@withContext
            screening.countOnce(emptied.counted)
            dislikes.accept(screening, more)
        }
    }
}

/** 还在 [queue] 的结尾放着 [song]。队列是大家的、在别的设备上，或者用户定了放完就停时，都不替他接着放 */
private fun isEnding(song: SongItem, queue: List<SongItem>): Boolean {
    val timer = PlayerManager.sleepTimerManager.timerState.value
    return PlayerScriptPort.isStillOn(song, queue) && PlayerScriptPort.queueIndex in queue.indices && PlayerScriptPort.songAhead == null &&
        PlayerManager.repeatModeFlow.value == Player.REPEAT_MODE_OFF &&
        !PlayerScriptPort.queueIsShared && !PlayerScriptPort.queueIsRemote &&
        !(timer.isActive && timer.mode == SleepTimerMode.FINISH_PLAYLIST)
}

private suspend fun writeNowPlayingText(playback: ModPlayback) {
    PlayerScriptPort.provideLyricLines(true)
    try {
        combine(
            PlayerManager.currentSongFlow.distinctUntilChangedBy { it?.stableKey() },
            PlayerScriptPort.lyricLine.distinctUntilChangedBy { it?.songKey to it?.index },
            currentOutputs().onStart { emit(ModOutput.Other) }.distinctUntilChanged(), ::Triple
        ).collectLatest { (song, line, output) ->
            if (song == null) return@collectLatest
            awaitPlaying()
            val key = song.stableKey()
            val shown = playback.shownText(song, sungLine(line, key).takeIf { it.index >= 0 }, output)
            PlayerModSignals.nowPlayingText.value = shown?.let { NowPlayingText(key, it.title, it.subtitle) }
        }
    } finally {
        PlayerModSignals.nowPlayingText.value = null
        PlayerScriptPort.provideLyricLines(false)
    }
}
