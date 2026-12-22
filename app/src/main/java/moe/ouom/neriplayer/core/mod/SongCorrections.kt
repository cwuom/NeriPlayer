package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

/**
 * 记住模组把哪些歌改成了什么样。同一首歌再次播放时不用再问，不再需要时能改回去
 *
 * [ask] 拿原来的歌去问，[apply] 把播放队列里的 `song` 显示成 `wanted` 的样子
 */
internal class SongCorrections(
    private val ask: suspend (SongItem) -> SongItem, private val apply: suspend (song: SongItem, wanted: SongItem) -> Unit
) {
    private class Correction(val original: SongItem, val wanted: SongItem, val askedWith: Any)

    private val known = object : LinkedHashMap<String, Correction>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Correction>?) = size > MAX_KNOWN
    }

    /** [mods] 换了一份，说明装了新版本或者改了设置，要拿原来的歌名重新问 */
    suspend fun correct(song: SongItem, mods: Any) {
        val key = song.stableKey()
        // 两种都不像，说明歌单刷新过，歌曲自己的信息变了
        val seen = known[key]?.takeIf { song.looksLike(it.wanted) || song.looksLike(it.original) }
        val original = seen?.original ?: song
        val correction = seen?.takeIf { it.askedWith === mods } ?: Correction(original, ask(original), mods)
        known[key] = correction
        if (!song.looksLike(correction.wanted)) apply(song, correction.wanted)
    }

    /** 模组停用以后，队列里的歌恢复原来的名字和封面 */
    suspend fun restore() = withContext(NonCancellable) {
        for (correction in known.values) if (!correction.original.looksLike(correction.wanted)) apply(correction.wanted, correction.original)
        known.clear()
    }

    private fun SongItem.looksLike(other: SongItem) = name == other.name && artist == other.artist && coverUrl == other.coverUrl

    private companion object {
        const val MAX_KNOWN = 300
    }
}
