package moe.ouom.neriplayer.core.mod

import kotlin.math.max
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.core.player.lyrics.output.PlayingLyricLine
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.hook.ClimaxSpan
import moe.ouom.neriplayer.mod.hook.MoodPart
import moe.ouom.neriplayer.mod.hook.SongAnalysis
import moe.ouom.neriplayer.mod.hook.SungLine
import moe.ouom.neriplayer.mod.hook.SungWord
import moe.ouom.neriplayer.mod.manifest.ModHook

// 这里只有和系统无关的部分，iOS 版编的是同一份

internal const val LIBRARY_QUIET_MILLIS = 1_000L

/** 一下子变了很多首的是同步或导入，不逐首报 */
private const val MAX_FAVORITE_CHANGES = 20

/** 有模组订阅 [wanted] 里的任意一个时才运行 [follow]，没有人要时停下 */
internal suspend fun ModManager.whileWanted(vararg wanted: ModHook, follow: suspend () -> Unit) {
    mods.map { wanted.any(hooks::isActive) }.distinctUntilChanged().collectLatest { if (it) follow() }
}

/** 同 [whileWanted]，订阅的模组换了一批或者更新了也从头来过，被关掉的那个留下的东西由 [follow] 收走 */
internal suspend fun ModManager.whileAnswered(hook: ModHook, follow: suspend () -> Unit) =
    listenersOf(hook).distinctUntilChanged().collectLatest { if (it.isNotEmpty()) follow() }

/** 订阅了 [hook] 的模组，各自是哪个版本 */
internal fun ModManager.listenersOf(hook: ModHook): Flow<List<Any>> =
    mods.map { all -> hooks.listeners(hook).map { id -> id to all.firstOrNull { it.id == id }?.sha256 } }

/** [lists] 里的第一份是原来就收藏着的，不算变化 */
@OptIn(FlowPreview::class)
internal suspend fun reportFavoriteChanges(lists: Flow<List<SongItem>>, report: suspend (SongItem, Boolean) -> Unit) {
    val favorites = lists.distinctUntilChanged()
    // 从读出来的那一刻比起，之后马上收藏的也算
    var before = favorites.first()
    favorites.debounce(LIBRARY_QUIET_MILLIS).collect { now ->
        val changes = favoriteChanges(before, now)
        before = now
        if (changes.size <= MAX_FAVORITE_CHANGES) changes.forEach { (song, favorite) -> report(song, favorite) }
    }
}

/** 哪些歌新收藏了，哪些取消了。只换了顺序或改了歌名的不算 */
internal fun favoriteChanges(before: List<SongItem>, now: List<SongItem>): List<Pair<SongItem, Boolean>> {
    val old = before.associateBy(SongItem::stableKey)
    val new = now.associateBy(SongItem::stableKey)
    return (new - old.keys).values.map { it to true } + (old - new.keys).values.map { it to false }
}

/** 歌词还没加载、属于上一首歌，或者两句之间，都当作没有在唱 */
internal fun sungLine(line: PlayingLyricLine?, songKey: String): SungLine {
    val entry = line?.entry?.takeIf { line.songKey == songKey } ?: return SungLine(-1, "", null, 0L, 0L, emptyList())
    fun inSong(lyricMs: Long) = max(0L, lyricMs - line.offsetMs)
    var from = 0
    val words = entry.words.orEmpty().mapNotNull { word ->
        val to = (from + word.charCount).coerceAtMost(entry.text.length)
        val text = entry.text.substring(from, to)
        from = to
        if (text.isEmpty()) null else SungWord(text, inSong(word.startTimeMs), inSong(word.endTimeMs))
    }
    return SungLine(line.index, entry.text, line.translation, inSong(entry.startTimeMs), inSong(entry.endTimeMs), words)
}

internal fun analysisOf(insight: TrackInsight): SongAnalysis? {
    val mood = insight.mood
    // 粗略估计的主高潮还没有得到印证，应用自己也不画出来
    val chorus = insight.chorus?.takeIf { !it.tentative }
    if (mood == null && chorus == null) return null
    return SongAnalysis(
        bpm = mood?.bpm,
        climaxes = chorus?.let { listOf(it.main) + it.others }.orEmpty().sortedBy(ChorusSpan::startMs).map { ClimaxSpan(it.startMs, it.endMs) },
        moods = mood?.moods.orEmpty().map { MoodPart(it.mood.storageKey, it.weight, energy = it.mood.arousal, brightness = it.mood.valence) },
        tags = mood?.tags.orEmpty()
    )
}
