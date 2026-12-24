package moe.ouom.neriplayer.kmp.mod

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.PlayerState
import moe.ouom.neriplayer.kmp.playback.RepeatMode
import moe.ouom.neriplayer.mod.broker.ModLyrics
import moe.ouom.neriplayer.mod.broker.ModPlayer
import moe.ouom.neriplayer.mod.broker.ModPlayerState
import moe.ouom.neriplayer.mod.broker.ModQueue
import moe.ouom.neriplayer.mod.broker.ModRepeat

internal val repeats = mapOf(RepeatMode.OFF to ModRepeat.Off, RepeatMode.ALL to ModRepeat.All, RepeatMode.ONE to ModRepeat.One)

/** 模组操作播放器的入口，走的都是用户点按钮的那条路，一起听房间的限制同样有效 */
internal class HostPlayer(
    private val player: PlayerController, private val songs: SongBridge, private val main: CoroutineDispatcher,
    private val lyricTexts: suspend (Song) -> LyricTexts
) : ModPlayer {
    /** 只放了试听时，说明是怎么回事 */
    @Volatile
    var limitOf: (Song, ResolvedStream?) -> PlaybackLimit? = { _, _ -> null }

    /** 会从后台线程调用，只读一份不可变的状态 */
    override fun upcoming(): List<SongItem> {
        val state = player.state.value
        if (!state.wantsToPlay) return emptyList()
        return listOfNotNull(state.song, state.queue.takeIf { it.songs.size > 1 }?.advance()?.current).map(songs::item)
    }

    override suspend fun state(): ModPlayerState = onMain { stateOf(player.current) }

    fun stateOf(state: PlayerState, song: Song? = state.song, playing: Boolean = state.wantsToPlay, positionMs: Long = player.positionMs()) = ModPlayerState(
        song = song?.let(songs::item), playing = playing, positionMs = positionMs,
        // 还没读到真正时长时，用歌曲信息里写的
        durationMs = state.durationMs.takeIf { it > 0 && song?.key == state.song?.key } ?: song?.durationMs ?: 0L,
        repeat = repeats.getValue(state.queue.repeat), shuffle = state.queue.shuffled, speed = state.rate,
        limit = song?.let { limitOf(it, state.stream ?: return@let null) }
    )

    override suspend fun queue(): ModQueue {
        val queue = onMain { player.current.queue }
        return ModQueue(songs.items(queue.songs), queue.index.takeIf(queue.songs.indices::contains) ?: -1)
    }

    override suspend fun lyrics(): ModLyrics? {
        val song = onMain { player.current.song } ?: return null
        val texts = forMods { lyricTexts(song) }
        return ModLyrics(texts.lyric.ifEmpty { null }, texts.translation.ifEmpty { null }, texts.romanization.ifEmpty { null })
    }

    override suspend fun play() = onMain { player.resume() }

    override suspend fun pause() = onMain { player.pause() }

    override suspend fun toggle() = onMain { player.togglePlay() }

    override suspend fun next() = onMain { player.next() }

    override suspend fun previous() = onMain { player.stepBack() }

    override suspend fun seekTo(positionMs: Long) = onMain { player.seekTo(positionMs) }

    override suspend fun setRepeat(mode: ModRepeat) = onMain { player.setRepeat(repeats.entries.first { it.value == mode }.key) }

    override suspend fun setShuffle(enabled: Boolean) = onMain { if (player.current.queue.shuffled != enabled) player.toggleShuffle() }

    override suspend fun setSpeed(speed: Float) = onMain { player.changeRate(speed) }

    override suspend fun playSongs(songs: List<SongItem>, index: Int) {
        val chosen = songs.getOrNull(index)?.let { this.songs.song(it) }
        val list = this.songs.songs(songs)
        onMain { player.playFromMod(list, list.indexOfFirst { it.key == chosen?.key }.coerceAtLeast(0)) }
    }

    override suspend fun skipTo(index: Int) = onMain { player.jumpTo(index) }

    /** 房间不让改队列时，加歌的方法什么也不做也不报错，只能看队列变了没有 */
    override suspend fun enqueue(songs: List<SongItem>, next: Boolean): Int {
        val list = this.songs.songs(songs)
        if (onMain { player.current.queue.songs.isEmpty() }) {
            onMain { player.playFromMod(list, 0) }
            return onMain { player.current.queue.songs.size }
        }
        return onMain {
            val before = player.current.queue
            if (next) player.playNext(list) else player.append(list)
            if (player.current.queue == before) 0 else list.distinctBy { it.key }.count { song -> next || before.songs.none { it.key == song.key } }
        }
    }

    private suspend fun <T> onMain(action: suspend () -> T): T = withContext(main) { action() }
}
