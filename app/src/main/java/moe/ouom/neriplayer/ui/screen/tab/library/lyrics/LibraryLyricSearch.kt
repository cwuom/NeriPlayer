package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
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

    /** 结果后面有没有一行说明 */
    val hasStatus: Boolean
        get() = if (step == LyricSearchStep.DONE) elsewhere != null || nothingMore else step != LyricSearchStep.IDLE
}

/** 一次歌词搜索要用到的东西，测试时换成假的 */
internal class LyricSearchSources(
    val cached: (key: String) -> Flow<CachedLyricResult>,
    /** 不能联网时为空 */
    val online: (suspend (words: String, key: String) -> OnlineLyricResult)?,
    /** 可以不等用户点就联网 */
    val asksItself: Boolean = true
)

/**
 * 先搜本机存过的歌词，再决定要不要联网
 *
 * 本机什么都没找到时自己去联网；已经有结果的，用户点了才去，免得每输入几个字就发一次请求
 */
@Stable
internal class LibraryLyricSearch(private val background: CoroutineDispatcher = Dispatchers.Default) {
    var view by mutableStateOf(LyricSearchView())
        private set

    /** 能不能联网。结果里的封面也按这个来，只听本地音乐时不去下载 */
    var online by mutableStateOf(false)

    private val requests = Channel<Unit>(Channel.CONFLATED)

    /** 已经搜完的那一次。切到别的页面再回来时不用重搜，联网找到的歌也还在 */
    private var answered: Any? = null

    private var shownWords = ""

    fun askOnline() {
        requests.trySend(Unit)
    }

    fun clear() {
        answered = null
        view = LyricSearchView()
    }

    /** [otherMatches] 等歌单搜索结束后告诉这里有没有别的结果 */
    suspend fun search(words: String, sources: LyricSearchSources, otherMatches: suspend () -> Boolean) {
        val question = words to sources
        if (answered == question) return
        answered = null
        if (lyricSearchWeight(words) < MIN_WEIGHT) return clear()
        startReading(words)
        val key = keyAfterPause(words)
        if (lyricSearchWeight(key) < MIN_WEIGHT) return clear()
        val complete = searchSaved(sources, key)
        val online = sources.onlineFor(key)
        if (online == null) {
            view = view.copy(step = LyricSearchStep.DONE)
        } else {
            // 本机没搜完整时，没有结果不代表真的没有，不能就这样把歌词发出去
            askUntilAnswered(online, words, key, sources.asksItself && complete, otherMatches)
        }
        answered = question
    }

    /** 不能联网，或者词太短不值得问时为空 */
    private fun LyricSearchSources.onlineFor(key: String) = online.takeIf { lyricSearchWeight(key) >= MIN_ONLINE_WEIGHT }

    /** 接着输入时留着上一批结果，列表不会每敲一个字就闪一下；整句换掉了就不留 */
    private fun startReading(words: String) {
        val typingOn = words.startsWith(shownWords) || shownWords.startsWith(words)
        view = LyricSearchView(LyricSearchStep.READING, if (typingOn) view.hits else emptyList())
        shownWords = words
    }

    private suspend fun keyAfterPause(words: String): String {
        delay(TYPING_PAUSE_MS)
        // 第一次归一要读简繁对照表，不能占着界面线程
        return withContext(background) { lyricSearchKey(words) }
    }

    /** 返回本机的歌词是不是都看过了 */
    private suspend fun searchSaved(sources: LyricSearchSources, key: String): Boolean {
        var complete = true
        sources.cached(key).collect { result ->
            complete = result.complete
            view = LyricSearchView(LyricSearchStep.READING, result.hits)
        }
        return complete
    }

    private suspend fun askUntilAnswered(
        online: suspend (String, String) -> OnlineLyricResult,
        words: String,
        key: String,
        asksItself: Boolean,
        otherMatches: suspend () -> Boolean
    ) {
        waitToAsk(asksItself, otherMatches)
        while (!ask(online, words, key)) requests.receive()
    }

    private suspend fun waitToAsk(asksItself: Boolean, otherMatches: suspend () -> Boolean) {
        requests.tryReceive()
        if (!asksItself || view.hits.isNotEmpty() || otherMatches()) {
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
