package moe.ouom.neriplayer.kmp.playback

/** JVM 只用来跑测试，没有界面线程 */
internal actual fun isMainThread(): Boolean = false
