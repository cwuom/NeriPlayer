package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels

// 这里和系统无关，iOS 版编的是同一份

/** 连着切歌时不必每一首都去问 */
internal const val SETTLE_MILLIS = 1_000L

/** 放一个队列时，换歌和播放命令紧挨着来，等这么一下就只问一次 */
private const val TOGETHER_MILLIS = 50L

/**
 * 记住模组把哪些歌改成了什么样，同一首歌再次播放时不用再问。回答的模组变了就要换一个新的
 *
 * [ask] 拿原来的歌去问，[apply] 把播放队列里的 `song` 显示成 `wanted` 的样子。原来是什么样由 [SongLabels] 记着，
 * 答案忘掉几首也能改回去，改回去用 [before]
 */
internal class SongCorrections(
    private val ask: suspend (SongItem) -> SongItem, private val apply: suspend (song: SongItem, wanted: SongItem) -> Unit
) {
    private class Answer(val asked: SongItem, val wanted: SongItem)

    /** 这里改过的一首歌，[from] 是改之前显示的样子，可能是模组在列表里改的 */
    private class Change(val from: SongItem, val to: SongItem)

    private val changed = HashMap<String, Change>()

    private val known = LinkedHashMap<String, Answer>()

    suspend fun correct(song: SongItem) {
        val original = SongLabels.original(song)
        val key = original.stableKey()
        // 歌单刷新过，歌曲自己的信息变了就重新问
        val answer = known[key]?.takeIf { original.looksLike(it.asked) } ?: Answer(original, ask(original)).also { remember(key, it) }
        // 没有要改的就不动，它现在的名字可能是另一个模组在列表里改的
        if (answer.wanted.looksLike(original) || answer.wanted.looksLike(song)) return
        val earlier = changed[key]?.takeIf { song.looksLike(it.to) }
        changed[key] = Change(earlier?.from ?: song, answer.wanted)
        apply(song, answer.wanted)
    }

    /** [song] 在这里改之前显示的样子。这里没有改过的原样返回，它的名字是别处改的，不归这里管 */
    fun before(song: SongItem): SongItem {
        val change = changed[song.stableKey()]?.takeIf { !song.looksLike(it.from) } ?: return song
        val original = SongLabels.original(song)
        // 改过以后用户又编辑了这首歌，只换掉模组改的那几样
        if (!song.looksLike(change.to) || original.looksLike(change.from)) return original
        val from = change.from
        return SongLabels.remember(original, original.copy(name = from.name, artist = from.artist, coverUrl = from.coverUrl))
    }

    private fun remember(key: String, answer: Answer) {
        known[key] = answer
        if (known.size > MAX_KNOWN) known.remove(known.keys.first())
    }

    private fun SongItem.looksLike(other: SongItem) = name == other.name && artist == other.artist && coverUrl == other.coverUrl

    private companion object {
        const val MAX_KNOWN = 300
    }
}

/** 每次开始播放时改好这一首。重新放一个队列时，队列里又是歌单里原来的样子，放的还是同一首也要再改一次 */
internal suspend fun SongCorrections.follow(starts: Flow<SongItem>, playing: suspend () -> Unit, next: () -> SongItem?) =
    starts.collectLatest { song ->
        playing()
        delay(TOGETHER_MILLIS)
        correct(song)
        // 下一首提前问好，切过去时一开始就是对的
        delay(SETTLE_MILLIS)
        next()?.let { correct(it) }
    }
