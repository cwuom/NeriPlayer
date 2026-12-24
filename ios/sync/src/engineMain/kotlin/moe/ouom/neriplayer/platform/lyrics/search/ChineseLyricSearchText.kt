package moe.ouom.neriplayer.platform.lyrics.search

import moe.ouom.neriplayer.kmp.text.toSimplifiedChinese

/** 安卓用系统自带的转换表，这里换成苹果系统的那份 */
fun toSimplifiedChineseForDomesticSearch(value: String): String = if (value.isBlank()) value else toSimplifiedChinese(value)
