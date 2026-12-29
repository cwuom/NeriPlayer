package moe.ouom.neriplayer.kmp

import moe.ouom.neriplayer.lanltw.discovery.BonjourScope
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

internal actual fun temporaryDatabasePath(): String = NSTemporaryDirectory() + "neri-core-" + NSUUID().UUIDString + ".db"

internal actual fun testEnvironment(name: String): String? = NSProcessInfo.processInfo.environment[name]?.toString()

internal actual fun markSkipped(name: String) = println("skipped: $name is not set")

internal actual fun currentThreadId(): Long = NSThread.currentThread.hash.toLong()

internal actual fun keepRoomsPrivate() { BonjourScope.network = BonjourScope.THIS_DEVICE }
