package moe.ouom.neriplayer.kmp.mod

import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.mod.sungLine
import moe.ouom.neriplayer.core.player.lyrics.output.ModLyricLineFeed
import moe.ouom.neriplayer.core.player.lyrics.output.PlayingLyricLine
import moe.ouom.neriplayer.core.player.metadata.EXTERNAL_BLUETOOTH_LYRIC_STALE_GRACE_MS
import moe.ouom.neriplayer.core.player.metadata.lastStartedLyricIndex
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.hook.reportLine

/** 告诉模组正在唱哪一行。没有模组要时不为它读歌词，也不跟着进度跑 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModLyricLines internal constructor(
    private val manager: ModManager, private val player: PlayerController, private val songs: SongBridge, private val main: CoroutineDispatcher,
    private val ui: CoroutineScope
) {
    private class Shown(val key: String, val entries: List<LyricEntry>, val offsetMs: Long)

    private data class Moment(val key: String?, val playing: Boolean, val rate: Float, val seeks: Int)

    private val shown = MutableStateFlow<Shown?>(null)
    private val isWanted = MutableStateFlow(false)

    /** 变成 true 以后，每换一首歌界面都要把歌词读出来，用 [show] 交过来 */
    fun observeWanted(onChange: (Boolean) -> Unit): Subscription = Subscription(ui.launch { isWanted.collect { onChange(it) } })

    /** [offsetMs] 是来源默认的提前量加上用户给这首歌单独调的 */
    fun show(song: Song, lyrics: Lyrics, offsetMs: Long) {
        if (!isWanted.value) return
        shown.value = if (lyrics.isSynced && lyrics.lines.isNotEmpty()) Shown(song.key, lyrics.entries { it.text to it.translation }, offsetMs) else null
    }

    fun clear() {
        shown.value = null
    }

    internal suspend fun follow() = coroutineScope {
        val feed = ModLyricLineFeed().apply { wanted = true }
        isWanted.value = true
        try {
            val moments = player.state.map { Moment(it.song?.key, it.status == PlaybackStatus.PLAYING, it.rate, it.seeks) }.distinctUntilChanged()
            launch { combine(shown, moments) { lyrics, moment -> lyrics to moment }.collectLatest { (lyrics, moment) -> track(feed, lyrics, moment) } }
            report(feed, moments.map { it.playing to it.rate }.distinctUntilChanged())
        } finally {
            isWanted.value = false
            shown.value = null
        }
    }

    /** 睡到下一次换行，不按固定的间隔刷新 */
    private suspend fun track(feed: ModLyricLineFeed, lyrics: Shown?, moment: Moment) {
        if (lyrics == null || lyrics.key != moment.key) return feed.clear()
        while (true) {
            val position = withContext(main) { player.positionMs() }
            feed.update(lyrics.key, lyrics.entries, emptyMap(), position, lyrics.offsetMs, moment.rate)
            if (!moment.playing) return
            val wait = untilChange(lyrics.entries, position + lyrics.offsetMs) / moment.rate.coerceAtLeast(MIN_RATE)
            delay(wait.toLong().coerceIn(MIN_WAIT_MILLIS, MAX_WAIT_MILLIS))
        }
    }

    /** 下一行开始，或者这一行唱完又过了一阵，两样里先到的 */
    private fun untilChange(entries: List<LyricEntry>, lyricMs: Long): Long {
        val index = lastStartedLyricIndex(entries, lyricMs)
        val next = entries.getOrNull(index + 1)?.let { it.startTimeMs - lyricMs } ?: Long.MAX_VALUE
        val end = entries.getOrNull(index)?.let { it.endTimeMs + EXTERNAL_BLUETOOTH_LYRIC_STALE_GRACE_MS + 1 - lyricMs }?.takeIf { it > 0 } ?: Long.MAX_VALUE
        return minOf(next, end)
    }

    private suspend fun report(feed: ModLyricLineFeed, motion: Flow<Pair<Boolean, Float>>) {
        var last: PlayingLyricLine? = null
        combine(feed.line, motion) { line, moving -> line to moving }.collect { (line, moving) ->
            val song = player.current.song ?: return@collect
            // 换行时行里带着准确的位置，暂停和变速时没有新的行，用播放器此刻的位置
            val position = if (line != null && line !== last) line.positionMs else withContext(main) { player.positionMs() }
            last = line
            manager.reportLine(songs.item(song), sungLine(line, song.key), moving.first, position, moving.second, Clock.System.now().toEpochMilliseconds())
        }
    }

    private companion object {
        const val MIN_RATE = 0.25f
        const val MIN_WAIT_MILLIS = 16L
        const val MAX_WAIT_MILLIS = 500L
    }
}
