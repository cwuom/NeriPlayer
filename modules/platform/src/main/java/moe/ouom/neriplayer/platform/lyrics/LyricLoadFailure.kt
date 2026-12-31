package moe.ouom.neriplayer.platform.lyrics

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/** 读歌词的各条路出错时都当作没有歌词，播放页这样就够了。要分清是没有还是没读到的，用 [watch] 来读 */
class LyricLoadFailure private constructor() : AbstractCoroutineContextElement(LyricLoadFailure) {
    @Volatile
    private var happened = false

    /** [hasFailed] 是途中有没有一步没读到，读到了结果也可能是真的 */
    class Attempt<T>(val result: T, val hasFailed: Boolean)

    companion object Key : CoroutineContext.Key<LyricLoadFailure> {
        private const val TOO_MANY_REQUESTS = 429
        private const val SERVER_ERROR = 500

        /** 出错的地方照常当作没读到，返回 [instead] */
        suspend fun <T> note(instead: T): T {
            currentCoroutineContext()[Key]?.happened = true
            return instead
        }

        /** 服务器忙不过来或者自己出错时不算答复；404 之类是说没有这首 */
        fun isUnanswered(statusCode: Int): Boolean = statusCode == TOO_MANY_REQUESTS || statusCode >= SERVER_ERROR

        /** 外面还有一层在等时，也让它知道 */
        suspend fun <T> attempt(load: suspend () -> T): Attempt<T> {
            val failure = LyricLoadFailure()
            val result = withContext(failure) { load() }
            if (failure.happened) note(Unit)
            return Attempt(result, failure.happened)
        }

        /** 确实没有歌词时返回空名单，途中出过错、最后也没读到时返回 null */
        suspend fun watch(load: suspend () -> List<LyricEntry>): List<LyricEntry>? {
            val attempt = attempt(load)
            return attempt.result.takeIf { it.isNotEmpty() || !attempt.hasFailed }
        }
    }
}
