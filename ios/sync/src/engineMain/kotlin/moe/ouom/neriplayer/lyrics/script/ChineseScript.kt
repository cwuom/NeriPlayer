package moe.ouom.neriplayer.lyrics.script

import moe.ouom.neriplayer.kmp.text.toSimplifiedChinese

/** 搜歌词时繁体字当简体字比。安卓那份还带着整套词表，这里只要逐字对照，用系统自带的 */
internal class ChineseScript private constructor(val converter: ChineseScriptConverter) {
    companion object {
        val SIMPLIFIED = ChineseScript(ChineseScriptConverter())
    }
}

internal class ChineseScriptConverter {
    /** 系统转换一次要几十微秒，几千首歌词逐字去问太慢，所以把常用汉字一次问完记成表。隔开来问，免得被当成词来转 */
    private val simplified: CharArray by lazy {
        val asked = (FIRST..LAST).toList()
        val answers = toSimplifiedChinese(asked.joinToString("\n")).split('\n')
        CharArray(asked.size) { index -> answers.getOrNull(index)?.singleOrNull() ?: asked[index] }
    }

    fun convert(character: Char): Char = if (character in FIRST..LAST) simplified[character - FIRST] else character

    private companion object {
        const val FIRST = '\u3400'
        const val LAST = '\u9FFF'
    }
}
