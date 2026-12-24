package moe.ouom.neriplayer.ui.viewmodel.mod

import java.util.concurrent.ConcurrentHashMap

/**
 * 真正拿去搜索的文字。模组每次改出来的不一定一样，一次搜索只在第一页问，后面几页接着用，拼起来才是同一次搜索的结果。
 *
 * 和系统无关，iOS 版编的是同一份
 */
internal class ModSearchWords(private val ask: suspend (source: String, query: String) -> String) {
    private class Asked(val query: String, val words: String)

    private val last = ConcurrentHashMap<String, Asked>()

    suspend fun of(source: String, query: String, page: Int): String {
        val asked = last[source]?.takeIf { page > 1 && it.query == query } ?: Asked(query, ask(source, query)).also { last[source] = it }
        return asked.words
    }
}
