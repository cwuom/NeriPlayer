@file:Suppress("PackageDirectoryMismatch")

package android.content

import java.io.File
import moe.ouom.neriplayer.common.R

/** 文案在界面层翻译，这里拿到的“文字”是资源名加参数，由 [R.message] 拼成一串 */
object Context {
    const val POWER_SERVICE = "power"

    val applicationContext: Context get() = this
    fun getSystemService(@Suppress("UNUSED_PARAMETER") name: String): Any? = null
    fun <T> getSystemService(@Suppress("UNUSED_PARAMETER") type: Any): T? = null

    /** 系统会自己清理的临时目录 */
    val cacheDir: File by lazy { File.createTempFile("neri", null).let { probe -> checkNotNull(probe.parentFile).also { probe.delete() } } }
    fun getString(id: Int, vararg args: Any): String = R.message(id, args.toList())
}
