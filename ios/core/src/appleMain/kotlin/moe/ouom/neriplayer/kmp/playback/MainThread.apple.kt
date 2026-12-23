package moe.ouom.neriplayer.kmp.playback

import platform.Foundation.NSThread

internal actual fun isMainThread(): Boolean = NSThread.isMainThread
