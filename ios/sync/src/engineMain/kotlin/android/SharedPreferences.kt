@file:Suppress("PackageDirectoryMismatch")

package android.content

/** 只有共用代码用到的几种类型。存在哪个文件由核心决定，见 [moe.ouom.neriplayer.data.sync.store.FilePreferences] */
interface SharedPreferences {
    val all: Map<String, Any?>

    fun contains(key: String): Boolean
    fun getBoolean(key: String, fallback: Boolean): Boolean
    fun getStringSet(key: String, fallback: Set<String>?): Set<String>?
    fun edit(): Editor

    interface Editor {
        fun putBoolean(key: String, value: Boolean): Editor
        fun putStringSet(key: String, values: Set<String>?): Editor
        fun remove(key: String): Editor
        fun clear(): Editor

        /** 存不下时返回 false，之前的内容不变 */
        fun commit(): Boolean
        fun apply()
    }
}
