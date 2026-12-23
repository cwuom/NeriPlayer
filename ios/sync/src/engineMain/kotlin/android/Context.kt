@file:Suppress("PackageDirectoryMismatch")

package android.content

import moe.ouom.neriplayer.common.R

/** 文案在界面层翻译，这里拿到的“文字”是资源名加参数，由 [R.message] 拼成一串 */
object Context {
    const val POWER_SERVICE = "power"

    val applicationContext: Context get() = this
    fun getSystemService(@Suppress("UNUSED_PARAMETER") name: String): Any? = null
    fun getString(id: Int, vararg args: Any): String = R.message(id, args.toList())
}
