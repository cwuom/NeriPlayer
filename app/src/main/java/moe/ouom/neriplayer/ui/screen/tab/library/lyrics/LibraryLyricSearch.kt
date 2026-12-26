package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.data.local.lyrics.CachedLyricResult
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.OnlineLyricResult
import moe.ouom.neriplayer.data.local.lyrics.withoutRepeats
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import moe.ouom.neriplayer.lyrics.search.lyricSearchWeight
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate

internal enum class LyricSearchStep {
    /** 没有搜索，或者搜索词太短 */
    IDLE,
    READING,

    /** 本机的歌词看完了，可以再联网找 */
    OFFERING,
    ASKING,
    FAILED,
    DONE
}

/** [elsewhere] 是联网认出来、但曲库里没有的那首歌；[nothingMore] 表示联网问过，没有找到更多 */
internal data class LyricSearchView(
    val step: LyricSearchStep = LyricSearchStep.IDLE,
    val hits: List<LyricHit> = emptyList(),
    val elsewhere: LyricSongCandidate? = null,
    val nothingMore: Boolean = false
) {
    /** 不会再有结果，也没有别的话要说，可以显示“什么都没找到” */
    val foundNothing: Boolean
        get() = hits.isEmpty() && elsewhere == null && (step == LyricSearchStep.IDLE || step == LyricSearchStep.DONE)
}

/** 一次歌词搜索要用到的东西，测试时换成假的 */
internal class LyricSearchSources(
    val cached: (key: String) -> Flow<CachedLyricResult>,
    /** 不能联网时为空 */
    val online: (suspend (words: String, key: String) -> OnlineLyricResult)?
)

/**
 * 先搜本机存过的歌词，再决定要不要联网
 *
 * 本机什么都没找到时自己去联网；已经有结果的，用户点了才去，免得每输入几个字就发一次请求
 */
@Stable
internal class LibraryLyricSearch {
    var view by mutableStateOf(LyricSearchView())
        private set

    private val requests = Channel<Unit>(Channel.CONFLATED)

    fun askOnline() {
        requests.trySend(Unit)
    }

    fun clear() {
        view = LyricSearchView()
    }

    /** [otherMatches] 等歌单搜索结束后告诉这里有没有别的结果 */
    suspend fun search(words: String, sources: LyricSearchSources, otherMatches: suspend () -> Boolean) {
        val key = lyricSearchKey(words)
        val weight = lyricSearchWeight(key)
        if (weight < MIN_WEIGHT) return clear()
        // 输入停下来之前留着上一批结果，列表不会每敲一个字就闪一下
        view = LyricSearchView(LyricSearchStep.READING, view.hits)
        delay(TYPING_PAUSE_MS)
        sources.cached(key).collect { view = LyricSearchView(LyricSearchStep.READING, it.hits) }
        val online = sources.online
        if (online == null || weight < MIN_ONLINE_WEIGHT) {
            view = view.copy(step = LyricSearchStep.DONE)
            return
        }
        waitToAsk(otherMatches)
        while (!ask(online, words, key)) requests.receive()
    }

    private suspend fun waitToAsk(otherMatches: suspend () -> Boolean) {
        requests.tryReceive()
        if (view.hits.isNotEmpty() || otherMatches()) {
            view = view.copy(step = LyricSearchStep.OFFERING)
            requests.receive()
        } else {
            delay(ONLINE_PAUSE_MS)
        }
    }

    private suspend fun ask(online: suspend (String, String) -> OnlineLyricResult, words: String, key: String): Boolean {
        view = view.copy(step = LyricSearchStep.ASKING)
        val answer = online(words, key)
        if (answer.failed) {
            view = view.copy(step = LyricSearchStep.FAILED)
            return false
        }
        val hits = (view.hits + answer.hits).withoutRepeats()
        val nothingMore = hits.size == view.hits.size && answer.elsewhere == null
        view = LyricSearchView(LyricSearchStep.DONE, hits, answer.elsewhere, nothingMore)
        return true
    }

    private companion object {
        /** 两个汉字或四个字母起搜；联网要再长一点，短词平台给的多半不相干 */
        const val MIN_WEIGHT = 4
        const val MIN_ONLINE_WEIGHT = 8
        const val TYPING_PAUSE_MS = 250L
        const val ONLINE_PAUSE_MS = 600L
    }
}
