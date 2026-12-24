package moe.ouom.neriplayer.mod.crash

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** 苹果平台看不到别的线程是不是在等锁，只能多等一会儿：不用等的话，写一个小文件早就做完了 */
internal suspend fun Deferred<*>.endsWithoutWaiting(): Boolean {
    withTimeoutOrNull(500) { while (!isCompleted) delay(5) }
    return isCompleted
}
