package moe.ouom.neriplayer.kmp.text

// JVM 目标只用来跑测试，没有系统转换表，原样返回
internal fun toSimplifiedChinese(text: String): String = text

internal fun pinyinOf(char: Char): String = char.toString()
