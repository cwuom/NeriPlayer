package moe.ouom.neriplayer.core.player.lyrics.floating

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.core.player.metadata.externalLyricTimeMs
import moe.ouom.neriplayer.core.player.metadata.findCurrentExternalBluetoothLyricIndex
import moe.ouom.neriplayer.core.player.metadata.lastStartedLyricIndex
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

internal data class FloatingLyricsContent(
    val songKey: String? = null,
    val lyric: String? = null,
    val translation: String? = null,
    val nextLyric: String? = null,
    val secondNextLyric: String? = null,
    val line: LyricEntry? = null,
    val offsetMs: Long = 0L,
    val silenceMs: Long? = null,
    private val heldLine: LyricEntry? = null,
    /** 横排在一句唱完后还会多留一会儿，跳转落在这段时间里时小岛不跟着留 */
    val skippedPastLine: Boolean = false
) {
    /** 横排和预览仍然留空，只有小岛在自然播放的短间隔里延续上一句 */
    val islandLine: LyricEntry?
        get() = if (skippedPastLine) {
            null
        } else {
            line ?: heldLine?.takeIf { silenceMs != null && silenceMs in 0 until MIN_FOLDED_MS }
        }
}

private const val MIN_FOLDED_MS = 3_000L

/** Owns an atomic lyric window. Immutable timeline inputs are cached until the active index changes. */
internal class FloatingLyricsContentSource {
    private val mutableContent = MutableStateFlow(FloatingLyricsContent())
    val content: StateFlow<FloatingLyricsContent> = mutableContent.asStateFlow()
    private var cachedLyrics: List<LyricEntry>? = null
    private var cachedTranslations: Map<Int, LyricEntry>? = null
    private var cachedIndex = Int.MIN_VALUE
    private var cachedSongKey: String? = null
    private var cachedOffsetMs = 0L

    @Synchronized
    fun update(
        songKey: String,
        lyrics: List<LyricEntry>,
        translations: Map<Int, LyricEntry>,
        positionMs: Long,
        offsetMs: Long,
        fromSeek: Boolean = false
    ) {
        val targetMs = externalLyricTimeMs(positionMs, offsetMs)
        val index = findCurrentExternalBluetoothLyricIndex(lyrics, targetMs)
        val sameTimeline = cachedLyrics === lyrics && cachedSongKey == songKey && cachedOffsetMs == offsetMs
        val sameLine = index >= 0 && cachedIndex == index && sameTimeline
        val skippedPastLine = index >= 0 && targetMs > lyrics[index].endTimeMs &&
            (fromSeek || (sameLine && mutableContent.value.skippedPastLine))
        if (sameLine && cachedTranslations === translations &&
            mutableContent.value.skippedPastLine == skippedPastLine
        ) {
            return
        }
        val current = lyrics.getOrNull(index)?.text.visibleText()
        cachedLyrics = lyrics
        cachedTranslations = translations
        cachedIndex = if (current == null) -1 else index
        cachedSongKey = songKey
        cachedOffsetMs = offsetMs
        mutableContent.value = if (current == null) {
            val startedIndex = lastStartedLyricIndex(lyrics, targetMs)
            val nextLine = lyrics.getOrNull(nextVisibleIndex(lyrics, startedIndex + 1))
            val prior = mutableContent.value.islandLine.takeIf { sameTimeline && !fromSeek }
            FloatingLyricsContent(
                songKey = songKey,
                silenceMs = nextLine?.let { next ->
                    val remaining = next.startTimeMs - targetMs
                    if (remaining < 0) Long.MAX_VALUE else remaining
                },
                heldLine = prior,
                offsetMs = offsetMs
            )
        } else {
            val nextIndex = nextVisibleIndex(lyrics, index + 1)
            val secondIndex = nextVisibleIndex(lyrics, nextIndex.takeIf { it >= 0 }?.plus(1) ?: lyrics.size)
            FloatingLyricsContent(
                songKey = songKey,
                lyric = current,
                translation = translations[index]?.text.visibleText(),
                nextLyric = lyrics.getOrNull(nextIndex)?.text.visibleText(),
                secondNextLyric = lyrics.getOrNull(secondIndex)?.text.visibleText(),
                line = lyrics.getOrNull(index),
                offsetMs = offsetMs,
                skippedPastLine = skippedPastLine
            )
        }
    }

    @Synchronized
    fun clear() {
        if (cachedLyrics == null && mutableContent.value.songKey == null) return
        cachedLyrics = null
        cachedTranslations = null
        cachedIndex = Int.MIN_VALUE
        cachedSongKey = null
        mutableContent.value = FloatingLyricsContent()
    }

    private fun nextVisibleIndex(lyrics: List<LyricEntry>, start: Int): Int {
        for (index in start until lyrics.size) {
            if (lyrics[index].text.isNotBlank()) return index
        }
        return -1
    }

    private fun String?.visibleText(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
}
