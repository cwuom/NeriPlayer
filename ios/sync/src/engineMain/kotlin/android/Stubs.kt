@file:Suppress("PackageDirectoryMismatch")

package android.os

/** 共用的数据类带着安卓的打包标记，这里只要名字存在 */
interface Parcelable

object SystemClock {
    fun elapsedRealtime(): Long = elapsedRealtimeNanos() / 1_000_000L
    fun elapsedRealtimeNanos(): Long = System.nanoTime()
}

/** 一起听的会话由调用方告诉它现在是不是主线程，这里只是默认值要用的名字 */
object Looper {
    fun myLooper(): Looper = this
    fun getMainLooper(): Looper = this
}

/** iOS 没有公共的存储根目录，按文件夹整理时退回默认值 */
object Environment {
    fun getExternalStorageDirectory(): java.io.File? = null
}

/** iOS 靠播放本身留在后台，没有唤醒锁这回事 */
class PowerManager private constructor() {
    fun newWakeLock(@Suppress("UNUSED_PARAMETER") level: Int, @Suppress("UNUSED_PARAMETER") tag: String): WakeLock = WakeLock()

    class WakeLock internal constructor() {
        val isHeld: Boolean get() = false
        fun setReferenceCounted(@Suppress("UNUSED_PARAMETER") value: Boolean) = Unit
        fun acquire(@Suppress("UNUSED_PARAMETER") timeoutMs: Long) = Unit
        fun release() = Unit
    }

    companion object {
        const val PARTIAL_WAKE_LOCK = 1
    }
}
