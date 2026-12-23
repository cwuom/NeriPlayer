@file:Suppress("PackageDirectoryMismatch")

package org.robolectric.shadows

import java.io.File

object ShadowStatFs {
    private const val BLOCK_BYTES = 4096L
    private val reported = HashMap<String, Long>()

    fun registerStats(directory: File, @Suppress("UNUSED_PARAMETER") blocks: Int, @Suppress("UNUSED_PARAMETER") free: Int, available: Int) {
        reported[directory.path] = available * BLOCK_BYTES
        // 与 Robolectric 相同，登记过的目录对里面的子目录也有效
        android.os.StatFs.simulated = { path -> generateSequence(File(path)) { it.parentFile }.firstNotNullOfOrNull { reported[it.path] } }
    }
}
