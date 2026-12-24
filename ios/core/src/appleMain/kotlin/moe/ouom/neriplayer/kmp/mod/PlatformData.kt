@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package moe.ouom.neriplayer.kmp.mod

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create

/** 交给界面的一段内容，在 Swift 里就是 Data，不用一个字节一个字节地搬 */
typealias PlatformData = NSData

internal fun ByteArray.asData(): PlatformData = if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }
