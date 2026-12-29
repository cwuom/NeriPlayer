package moe.ouom.neriplayer.platform.netease.api.crypto

import moe.ouom.neriplayer.kmp.crypto.Aes128

/** 安卓打包识曲指纹时按这个名字找加密，这里转给 iOS 自己的实现 */
object NeteaseCrypto {
    fun encryptEcb(plain: ByteArray, key: String): ByteArray = Aes128.encryptEcb(plain, key.encodeToByteArray())
}
