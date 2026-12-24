package moe.ouom.neriplayer.kmp.crypto

/** 系统安全随机数，会话密钥和签名盐都从这里取 */
internal expect fun secureRandomBytes(count: Int): ByteArray

internal fun secureRandomHex(bytes: Int): String = secureRandomBytes(bytes).toHex()
