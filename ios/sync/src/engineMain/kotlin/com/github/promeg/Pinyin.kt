@file:Suppress("PackageDirectoryMismatch")

package com.github.promeg.pinyinhelper

import moe.ouom.neriplayer.kmp.text.pinyinOf

object Pinyin {
    fun isChinese(char: Char): Boolean = char in '\u4e00'..'\u9fa5' || char == '\u3007'
    fun toPinyin(char: Char): String = if (isChinese(char)) pinyinOf(char) else char.toString()
}
