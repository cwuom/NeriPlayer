@file:Suppress("PackageDirectoryMismatch")

package java.net

import moe.ouom.neriplayer.kmp.jdk.SocketTransport

/** 测试只连本机 */
@Suppress("FunctionName", "UNUSED_PARAMETER")
fun Socket(host: String, port: Int): Socket = SocketTransport.open(port)
