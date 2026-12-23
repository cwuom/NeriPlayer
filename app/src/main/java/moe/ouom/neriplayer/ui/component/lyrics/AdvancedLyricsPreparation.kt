package moe.ouom.neriplayer.ui.component.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

private const val AdvancedLyricsPreparationCacheSize = 4
private val EmptyAdvancedSyncedLyrics = SyncedLyrics(emptyList())

internal val LocalAdvancedLyricsPreparationCache = staticCompositionLocalOf<AdvancedLyricsPreparationCache?> { null }

internal data class AdvancedLyricsPreparationInput(
    val rawLyrics: String?,
    val rawTranslatedLyrics: String?,
    val lyrics: List<LyricEntry>,
    val translatedLyrics: List<LyricEntry>,
    val showPhoneticAsTranslation: Boolean
)

internal class AdvancedLyricsPreparationCache(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** 同一首歌原来那份歌词的准备状态 */
    replacing: AdvancedLyricsPreparationCache? = null,
    private val build: (AdvancedLyricsPreparationInput) -> SyncedLyrics = ::buildPreparedAdvancedLyrics
) {
    private val entries = mutableListOf<AdvancedLyricsPreparationEntry>()

    /** 同一首歌的几份歌词（原文、换过字形的、换上逐词时间的）共用，最近显示的排在最后 */
    private val recent: MutableList<AdvancedLyricsPreparationEntry> = replacing?.recent ?: mutableListOf()

    /** 还没准备好时先显示原来那份歌词的结果，换上逐词时间的瞬间不会闪成空白 */
    fun shown(entry: AdvancedLyricsPreparationEntry): SyncedLyrics =
        entry.ready ?: standInFor(entry.input) ?: EmptyAdvancedSyncedLyrics

    private fun standInFor(input: AdvancedLyricsPreparationInput): SyncedLyrics? = recent
        .lastOrNull { it !in entries && it.input.showPhoneticAsTranslation == input.showPhoneticAsTranslation && it.ready != null }
        ?.ready

    fun entryFor(input: AdvancedLyricsPreparationInput): AdvancedLyricsPreparationEntry {
        val entry = entries.firstOrNull { it.input == input } ?: newEntry(input)
        recent.remove(entry)
        // 先丢没排好的：逐词时间可能换得比排版还快，排好的那份要留着顶替
        if (recent.size == AdvancedLyricsPreparationCacheSize) recent.remove(recent.firstOrNull { it.ready == null } ?: recent.first())
        recent.add(entry)
        return entry
    }

    private fun newEntry(input: AdvancedLyricsPreparationInput): AdvancedLyricsPreparationEntry {
        if (entries.size == AdvancedLyricsPreparationCacheSize) recent.remove(entries.removeAt(0))
        return AdvancedLyricsPreparationEntry(input, dispatcher, build).also(entries::add)
    }
}

internal class AdvancedLyricsPreparationEntry(
    val input: AdvancedLyricsPreparationInput,
    private val dispatcher: CoroutineDispatcher,
    private val build: (AdvancedLyricsPreparationInput) -> SyncedLyrics
) {
    var ready by mutableStateOf<SyncedLyrics?>(null)
        private set
    private val mutex = Mutex()

    suspend fun prepare() {
        mutex.withLock {
            if (ready != null) return
            val prepared = withContext(dispatcher) { build(input) }
            // 退出或换曲后即使解析迟到，也不能把取消任务的结果发布回页面
            currentCoroutineContext().ensureActive()
            ready = prepared
        }
    }
}

@Composable
internal fun rememberAdvancedSyncedLyrics(
    input: AdvancedLyricsPreparationInput
): SyncedLyrics {
    val localCache = remember { AdvancedLyricsPreparationCache() }
    val cache = LocalAdvancedLyricsPreparationCache.current ?: localCache
    val entry = remember(cache, input) { cache.entryFor(input) }
    LaunchedEffect(entry) { entry.prepare() }
    return cache.shown(entry)
}

internal fun buildPreparedAdvancedLyrics(input: AdvancedLyricsPreparationInput): SyncedLyrics =
    buildAdvancedSyncedLyrics(
        rawLyrics = input.rawLyrics,
        rawTranslatedLyrics = input.rawTranslatedLyrics,
        lyrics = input.lyrics,
        translatedLyrics = input.translatedLyrics,
        showPhoneticAsTranslation = input.showPhoneticAsTranslation
    )
