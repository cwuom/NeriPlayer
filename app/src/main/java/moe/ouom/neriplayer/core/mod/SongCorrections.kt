package moe.ouom.neriplayer.core.mod

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels

/**
 * 记住模组把哪些歌改成了什么样，同一首歌再次播放时不用再问。回答的模组变了就要换一个新的
 *
 * [ask] 拿原来的歌去问，[apply] 把播放队列里的 `song` 显示成 `wanted` 的样子。原来是什么样由 [SongLabels] 记着，
 * 这里忘掉几首也能改回去
 */
internal class SongCorrections(
    private val ask: suspend (SongItem) -> SongItem, private val apply: suspend (song: SongItem, wanted: SongItem) -> Unit
) {
    private class Answer(val asked: SongItem, val wanted: SongItem)

    private val known = object : LinkedHashMap<String, Answer>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Answer>?) = size > MAX_KNOWN
    }

    suspend fun correct(song: SongItem) {
        val original = SongLabels.original(song)
        val key = original.stableKey()
        // 歌单刷新过，歌曲自己的信息变了就重新问
        val answer = known[key]?.takeIf { original.looksLike(it.asked) } ?: Answer(original, ask(original)).also { known[key] = it }
        // 没有要改的就不动，它现在的名字可能是另一个模组在列表里改的
        if (!answer.wanted.looksLike(original) && !answer.wanted.looksLike(song)) apply(song, answer.wanted)
    }

    private fun SongItem.looksLike(other: SongItem) = name == other.name && artist == other.artist && coverUrl == other.coverUrl

    private companion object {
        const val MAX_KNOWN = 300
    }
}
