package moe.ouom.neriplayer.kmp.mod

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.mod.ui.TextOverrides

/**
 * 模组用安卓的资源名指定要改哪一句，iOS 的文字以中文为键，靠 `ios/tools/mod-texts.py` 生成的对照表换算。
 *
 * 模组管理、授权、登录和安全模式用到的文字不在表里，所以谁也改不了。占位符按安卓的规则核对，对不上的一条不生效
 */
internal class ModWording(private val path: String) {
    /** [text] 是安卓的原文；[keys] 是 iOS 里同样的几句，后面依次是安卓第 1、2… 个占位在这一句里的写法 */
    @Serializable
    private class Entry(val text: String, val keys: Map<String, List<String>>)

    /** 真的有模组改文字时才读 */
    private val table by lazy { LenientJson.decodeFromString(MapSerializer(String.serializer(), Entry.serializer()), File(path).readBytes().decodeToString()) }

    /** 从安卓的名字换成 iOS 的键 */
    fun of(texts: Map<String, String>): Map<String, String> = if (texts.isEmpty()) emptyMap() else buildMap {
        for ((name, text) in texts) {
            val entry = table[name]?.takeIf { !TextOverrides.isProtected(name) && TextOverrides.isUsable(it.text, text) } ?: continue
            for ((key, kinds) in entry.keys) put(key, if (kinds.isEmpty()) text else rewrite(text, kinds))
        }
    }

    private fun rewrite(text: String, kinds: List<String>): String {
        var next = 0
        return placeholder.replace(text) { match -> if (match.value == "%%") "%%" else kinds[(match.groupValues[1].toIntOrNull() ?: ++next) - 1] }
    }

    private companion object {
        val placeholder = Regex("%(?:(\\d+)\\$)?(?:%|[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z])")
    }
}
