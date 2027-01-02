package moe.ouom.neriplayer.kmp.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchSources
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchStep
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchSteps
import moe.ouom.neriplayer.ui.screen.tab.library.lyrics.LyricSearchView

/** 歌词搜索走到哪一步。[OFFERING] 是本机的看完了，可以再联网找；[FAILED] 是联网没问到，可以再试 */
enum class LyricStage { IDLE, READING, OFFERING, ASKING, FAILED, DONE }

enum class LyricSpotKind { PLAYLIST, COLLECTION, DOWNLOADS, HISTORY }

/** 搜到的歌在哪里。[name] 是存着的歌单名，系统歌单和下载、历史由界面起名 */
data class LyricSpot(val kind: LyricSpotKind, val name: String = "", val playlistId: Long = 0, val collection: CollectionRef? = null)

/**
 * 按歌词找到的一首歌。[line] 是对上的那一句，从 [matchStart] 开始的 [matchLength] 个 UTF-16 单元是搜的那几个字；
 * 空着表示没有核对过它的歌词。[isSameSong] 为 false 时只有歌名一样
 */
data class LyricFinding(
    val song: Song,
    val line: String,
    val matchStart: Int,
    val matchLength: Int,
    val isSameSong: Boolean,
    val spots: List<LyricSpot>
)

/**
 * [words] 是搜的哪一句，和搜索框里的不一样时说明还没轮到它。[elsewhereTitle] 是联网认出来、但这里没有的那首歌；
 * [foundNoMore] 是联网问过，没有更多了
 */
data class LyricFindings(
    val words: String = "",
    val stage: LyricStage = LyricStage.IDLE,
    val songs: List<LyricFinding> = emptyList(),
    val elsewhereTitle: String? = null,
    val elsewhereArtist: String = "",
    val foundNoMore: Boolean = false
) {
    /** 不会再有结果，也没有别的话要说 */
    val isEmpty: Boolean get() = songs.isEmpty() && elsewhereTitle == null && (stage == LyricStage.IDLE || stage == LyricStage.DONE)
}

/**
 * 一个页面上的歌词搜索，只在主线程用。
 *
 * 先搜本机存过的歌词，再决定要不要联网，步骤和安卓是同一份代码；这里只管准备歌曲、记着搜到哪了
 */
class LyricSongSearch internal constructor(
    private val scope: CoroutineScope,
    private val engine: LyricSearchEngine,
    /** 在哪些歌里找 */
    private val shelf: LyricShelf
) {
    private val shown = MutableStateFlow(LyricFindings())
    private var songs: LyricSongs? = null
    private val steps = LyricSearchSteps { shown.value = it.toFindings() }
    private var question: Question? = null
    private var asking: Job? = null
    private var running: Job? = null
    private var prepared: Prepared? = null

    private data class Question(val words: String, val isOnline: Boolean, val asksItself: Boolean, val contents: Any)
    private class Prepared(val version: Any, val songs: Deferred<LyricSongs>)

    fun observe(onChange: (LyricFindings) -> Unit): Subscription = Subscription(scope.launch { shown.collect { onChange(it) } })

    /** 界面上列着的歌换了。只在一张列表里找时用。[isComplete] 为 false 时后面还有没载入的，没找到不代表没有 */
    fun setSongs(songs: List<Song>, isComplete: Boolean) {
        (shelf as? LyricShelf.Listed)?.show(songs, isComplete)
    }

    /**
     * 按名字找完以后再叫它。[hasOtherMatches] 是按名字有没有找到，什么都没有、[asksItself] 也允许时才会自己联网。
     * 同一句话、歌单也没变时不会重搜
     */
    fun search(words: String, isOnline: Boolean, asksItself: Boolean, hasOtherMatches: Boolean) {
        val text = words.trim()
        if (text.isEmpty()) return clear()
        asking?.cancel()
        asking = scope.launch {
            val contents = contents() ?: return@launch run { shown.value = LyricFindings(text) }
            val wanted = Question(text, isOnline, asksItself, contents)
            if (wanted == question && running?.isCancelled == false) return@launch
            running?.cancel()
            question = wanted
            running = scope.launch { steps.search(text, sources(wanted)) { hasOtherMatches } }
        }
    }

    fun askOnline() = steps.askOnline()

    /** 页面看不见了。没搜完的停下，回来时 [search] 会接着搜；只是在等用户点的留着，回来还是原来的样子 */
    fun pause() {
        asking?.cancel()
        if (shown.value.stage == LyricStage.OFFERING || shown.value.stage == LyricStage.FAILED) return
        running?.takeUnless { it.isCompleted }?.cancel()
    }

    /** 搜索框清空了，准备好的歌也不留着 */
    fun clear() {
        asking?.cancel()
        running?.cancel()
        running = null
        question = null
        prepared?.songs?.cancel()
        prepared = null
        songs = null
        steps.clear()
    }

    private suspend fun contents(): Any? = try {
        shelf.contents()
    } catch (error: NeriException) {
        NPLogger.w(TAG, "The library could not be read for a lyric search", error)
        null
    }

    private fun sources(question: Question) = LyricSearchSources(
        cached = { key -> flow { emitAll(engine.cached.search(ready().library, key)) } },
        online = if (question.isOnline) { words, key -> engine.online.search(ready().library, words, key) } else null,
        asksItself = question.asksItself,
        everyVersion = shelf is LyricShelf.Listed,
        shortestOnline = SHORTEST_ONLINE
    )

    /** 接着输入时用同一次整理，歌单、下载或播放记录变过才重来 */
    private suspend fun ready(): LyricSongs {
        val version = shelf.version()
        val current = prepared?.takeIf { it.version == version && !it.songs.isCancelled } ?: Prepared(version, scope.async(Dispatchers.Default) { shelf.read() }).also {
            prepared?.songs?.cancel()
            prepared = it
        }
        return current.songs.await().also { songs = it }
    }

    private fun LyricSearchView.toFindings() = LyricFindings(
        words = question?.words.orEmpty(),
        stage = when (step) {
            LyricSearchStep.IDLE -> LyricStage.IDLE
            LyricSearchStep.READING -> LyricStage.READING
            LyricSearchStep.OFFERING -> LyricStage.OFFERING
            LyricSearchStep.ASKING -> LyricStage.ASKING
            LyricSearchStep.FAILED -> LyricStage.FAILED
            LyricSearchStep.DONE -> LyricStage.DONE
        },
        songs = hits.mapNotNull { it.toFinding() },
        elsewhereTitle = elsewhere?.title,
        elsewhereArtist = elsewhere?.artist.orEmpty(),
        foundNoMore = nothingMore
    )

    private fun LyricHit.toFinding(): LyricFinding? {
        val known = songs ?: return null
        val excerpt = excerpt
        return LyricFinding(
            song = known.songs[song.mediaUri] ?: return null, line = excerpt?.text.orEmpty(), matchStart = excerpt?.start ?: 0,
            matchLength = excerpt?.let { it.end - it.start } ?: 0, isSameSong = sameSong,
            spots = places.mapNotNull(known.spots::get)
        )
    }

    private companion object {
        const val TAG = "LyricSongSearch"

        /** 四个汉字或八个字母。这里只按歌词找，不像安卓那样还按译名找 */
        const val SHORTEST_ONLINE = 8
    }
}
