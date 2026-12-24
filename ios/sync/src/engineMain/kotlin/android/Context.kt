@file:Suppress("PackageDirectoryMismatch")

package android.content

import java.io.File
import moe.ouom.neriplayer.common.R

/** 文案在界面层翻译，这里拿到的“文字”是资源名加参数，由 [R.message] 拼成一串 */
object Context {
    const val POWER_SERVICE = "power"
    const val MODE_PRIVATE = 0

    val applicationContext: Context get() = this
    fun getSystemService(@Suppress("UNUSED_PARAMETER") name: String): Any? = null
    fun <T> getSystemService(@Suppress("UNUSED_PARAMETER") type: Any): T? = null

    /** 每份设置存在哪由核心给，共用代码里默认的入口在这边不会用到 */
    fun getSharedPreferences(name: String, @Suppress("UNUSED_PARAMETER") mode: Int): SharedPreferences = error("no default place for $name")

    /** 系统会自己清理的临时目录 */
    val cacheDir: File by lazy { File.createTempFile("neri", null).let { probe -> checkNotNull(probe.parentFile).also { probe.delete() } } }
    fun getString(id: Int, vararg args: Any): String = R.message(id, args.toList())
}
