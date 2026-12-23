package moe.ouom.neriplayer.core.player.lyrics.output

import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.metadata.externalLyricTimeMs
import moe.ouom.neriplayer.core.player.metadata.findCurrentExternalBluetoothLyricIndex
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/**
 * 正在唱的一行。两句之间和前奏里 [entry] 是 null，[index] 是 -1
 *
 * [entry] 里的时间是歌词自己的时间，减去 [offsetMs] 才是歌曲里的位置
 */
class PlayingLyricLine(
    val songKey: String, val index: Int, val entry: LyricEntry?, val translation: String?, val offsetMs: Long, val positionMs: Long
)

/**
 * 给模组看的当前歌词行。没有模组要时 [wanted] 是 false，歌词不会为它加载，也不会为它多刷新进度
 *
 * 换行时送一次；拖动进度以后即使还在同一行也再送一次，逐字的时刻要重新数
 */
internal class ModLyricLineFeed(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val mutableLine = MutableStateFlow<PlayingLyricLine?>(null)
    val line: StateFlow<PlayingLyricLine?> = mutableLine

    @Volatile
    var wanted = false

    private var shownLyrics: List<LyricEntry>? = null
    private var shownTranslations: Map<Int, LyricEntry>? = null
    private var shownIndex = -1
    private var lastPositionMs = 0L
    private var lastAt = 0L

    fun update(
        songKey: String, lyrics: List<LyricEntry>, translations: Map<Int, LyricEntry>, positionMs: Long, offsetMs: Long, speed: Float
    ) {
        if (!wanted) return clear()
        val at = now()
        val jumped = positionMs < lastPositionMs - TOLERANCE_MILLIS ||
            positionMs > lastPositionMs + (at - lastAt) * abs(speed) + TOLERANCE_MILLIS
        lastPositionMs = positionMs
        lastAt = at
        val index = findCurrentExternalBluetoothLyricIndex(lyrics, externalLyricTimeMs(positionMs, offsetMs))
        val shown = mutableLine.value
        val same = !jumped && shown != null && shownIndex == index && shown.songKey == songKey && shown.offsetMs == offsetMs
        if (same && shownLyrics === lyrics && shownTranslations === translations) return
        shownLyrics = lyrics
        shownTranslations = translations
        shownIndex = index
        val entry = lyrics.getOrNull(index)?.takeIf { it.text.isNotBlank() }
        val translation = (translations[index]?.text ?: entry?.translation)?.takeIf { entry != null && it.isNotBlank() }
        mutableLine.value = PlayingLyricLine(songKey, if (entry == null) -1 else index, entry, translation, offsetMs, positionMs)
    }

    fun clear() {
        shownLyrics = null
        shownTranslations = null
        if (mutableLine.value != null) mutableLine.value = null
    }

    private companion object {
        const val TOLERANCE_MILLIS = 700L
    }
}
