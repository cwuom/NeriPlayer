package moe.ouom.neriplayer.core.mod.signal

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.data.model.SongItem

/** 模组答来接着放的歌，却全被「不喜欢」名单拦下了，记着是哪些、算没算过跳过。放到别的歌就重新记 */
internal class EmptiedAnswers(private val dislikes: PlaybackDislikes?) {
    private val held = MutableStateFlow(emptyList<SongItem>())
    private var askedAt: String? = null

    /** 这一首上已经算过一次跳过了 */
    var counted = false
        private set

    /** 拦下的歌里有放出来的，同一首歌上也值得再问一次。每次放出来换一个数 */
    val retries: Flow<Int> = flow {
        var round = 0
        emit(round)
        combine(held, dislikes?.blocked ?: flowOf(emptySet())) { songs, _ -> songs.any { dislikes?.blocks(it) == false } }
            .collect { freed ->
                if (freed) {
                    held.value = emptyList()
                    emit(++round)
                }
            }
    }

    /** 准备在 [songKey] 这一首上问 */
    fun askingAt(songKey: String) {
        if (askedAt == songKey) return
        askedAt = songKey
        counted = false
        held.value = emptyList()
    }

    /** 答来的 [songs] 全被拦下了。返回 true 时算一次跳过，同一首歌上再问来的不重复算。什么也没答时，之前拦下的还留着 */
    fun emptied(songs: List<SongItem>): Boolean {
        if (songs.isEmpty()) return false
        held.value = songs
        return !counted.also { counted = true }
    }
}
