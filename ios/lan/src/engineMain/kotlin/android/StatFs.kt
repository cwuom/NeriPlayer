@file:Suppress("PackageDirectoryMismatch")

package android.os

import java.io.File

class StatFs(private val path: String) {
    val availableBytes: Long get() = simulated?.invoke(path) ?: File(path).usableSpace

    internal companion object {
        /** 测试里假装磁盘快满了 */
        var simulated: ((String) -> Long?)? = null
    }
}
