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
    private var counted = false

    /** 拦下的歌里有放出来的，同一首歌上也值得再问一次。每次放出来换一个数 */
    val retries: Flow<Int> = flow {
        var round = 0
        emit(round)
        combine(held, dislikes?.blocked ?: flowOf(emptySet())) { songs, _ -> songs }.collect { songs ->
            // 还拦着的留下来：这次再问可能正好断网，等它们放出来还能再问
            val blocked = songs.filter { dislikes?.blocks(it) != false }
            if (blocked.size < songs.size) {
                held.compareAndSet(songs, blocked)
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

    /** 答来的 [songs] 全被拦下了。什么也没答时，之前拦下的还留着 */
    fun hold(songs: List<SongItem>) {
        if (songs.isNotEmpty()) held.value = songs
    }

    /** 又拦下了几首，这次算不算跳过。同一首歌上问几次都只算一次，不管有没有别的歌接上去 */
    fun countsNow(): Boolean = !counted.also { counted = true }
}
