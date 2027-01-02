package moe.ouom.neriplayer.common.coroutines

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** 有的内容要问好几处，出错时都当作没有，例如播放页读歌词，这样就够了。要分清是没有还是没读到的，用 [watch] 来读 */
class LoadFailure private constructor() : AbstractCoroutineContextElement(LoadFailure) {
    @Volatile
    private var happened = false

    /** [hasFailed] 是途中有没有一步没读到，读到了结果也可能是真的 */
    class Attempt<T>(val result: T, val hasFailed: Boolean)

    companion object Key : CoroutineContext.Key<LoadFailure> {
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
            val failure = LoadFailure()
            val result = withContext(failure) { load() }
            if (failure.happened) note(Unit)
            return Attempt(result, failure.happened)
        }

        /** 确实没有时返回空名单，途中出过错、最后也没读到时返回 null */
        suspend fun <T> watch(load: suspend () -> List<T>): List<T>? {
            val attempt = attempt(load)
            return attempt.result.takeIf { it.isNotEmpty() || !attempt.hasFailed }
        }
    }
}
