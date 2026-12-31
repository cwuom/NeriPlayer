package moe.ouom.neriplayer.core.player.metadata

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 读歌词的各条路出错时都当作没有歌词，播放页这样就够了。要分清的调用方把它放进协程上下文里 */
internal class LyricLoadFailure : AbstractCoroutineContextElement(LyricLoadFailure) {
    @Volatile
    private var happened = false

    companion object Key : CoroutineContext.Key<LyricLoadFailure> {
        /** 出错的地方照常当作没读到，返回 [instead] */
        suspend fun <T> note(instead: T): T {
            currentCoroutineContext()[Key]?.happened = true
            return instead
        }

        /** 确实没有歌词时返回空名单，途中出过错、最后也没读到时返回 null */
        suspend fun watch(load: suspend () -> List<LyricEntry>): List<LyricEntry>? {
            val failure = LyricLoadFailure()
            val lines = withContext(failure) { load() }
            return lines.takeIf { it.isNotEmpty() || !failure.happened }
        }
    }
}
