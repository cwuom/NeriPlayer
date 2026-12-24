@file:Suppress("PackageDirectoryMismatch")

package java.security

import java.math.BigInteger
import java.util.Base64

/** 只在测试里用的一对固定密钥，每次现算太慢 */
object TestKeys {
    const val PUBLIC =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCnDSy9sDjt3ebT3R5oqHu8ZtZQmfShq+ku41i5oIyA0zVsQj5Mxn/pP41RkoO9TkplH0b4TRGOgnd9CHbJuUD2AphEL4Si+STv" +
            "HuABQDfhbctqcPkc2JKbZms2YHfvRJiOvWKtwEtGQVczeURjuEKPQwghYwQ+ukpdQbSNEwdu9wIDAQAB"
    val exponent = BigInteger(
        "4e7cda30a5c399bf50dcea5f873ce2263b0b2703aef4e718c0770110f6660d812ef0968f3ef364d5ea8e336d6b885e6885ea9425c5d021ed1ac71c5af39c9ef034bf22f093f00d929fc2" +
            "a1c15d7042fbb60036e069f821362415073bf872aaab3f2e989ed3e04d02e6be4c67b48177a990c33b6269ac9e507265648ea68b8401", 16
    )
}

class KeyPair(val public: PublicKey)

class KeyPairGenerator private constructor() {
    fun initialize(bits: Int) = require(bits == 1024)

    fun generateKeyPair(): KeyPair =
        KeyPair(KeyFactory.getInstance("RSA").generatePublic(java.security.spec.X509EncodedKeySpec(Base64.getDecoder().decode(TestKeys.PUBLIC))))

    companion object {
        fun getInstance(@Suppress("UNUSED_PARAMETER") name: String) = KeyPairGenerator()
    }
}
