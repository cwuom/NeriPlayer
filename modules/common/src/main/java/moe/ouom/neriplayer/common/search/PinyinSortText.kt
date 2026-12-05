package moe.ouom.neriplayer.common.search

import com.github.promeg.pinyinhelper.Pinyin
import java.util.Locale

/**
 * 把汉字换成以空格分隔的拼音，其余字符原样保留
 *
 * 系统中文排序器会把汉字整体排在拉丁字母之后或之前，
 * 转成拼音后中英文标题才能按同一套 A–Z 顺序穿插，和主流播放器的字母索引一致
 */
fun pinyinSortText(text: String): String {
    if (text.none(Pinyin::isChinese)) return text
    val builder = StringBuilder(text.length * 3)
    text.forEach { char ->
        if (Pinyin.isChinese(char)) {
            if (builder.isNotEmpty() && builder.last() != ' ') builder.append(' ')
            builder.append(Pinyin.toPinyin(char).lowercase(Locale.ROOT)).append(' ')
        } else if (!(char.isWhitespace() && builder.lastOrNull() == ' ')) {
            builder.append(char)
        }
    }
    return builder.trim().toString()
}
