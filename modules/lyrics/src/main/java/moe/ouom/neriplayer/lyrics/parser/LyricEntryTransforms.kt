package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.LyricsEditorSeed
import moe.ouom.neriplayer.data.model.lyrics.LyricsEditorSource
import moe.ouom.neriplayer.data.model.lyrics.WordTiming

import moe.ouom.neriplayer.data.model.SongItem

fun List<LyricEntry>.flattenWordTimedEntries(): List<LyricEntry> {
    if (none { !it.words.isNullOrEmpty() }) {
        return this
    }
    return map { entry ->
        if (entry.words.isNullOrEmpty()) {
            entry
        } else {
            entry.copy(words = null)
        }
    }
}

fun List<LyricEntry>.hasWordTimedEntries(): Boolean = any { !it.words.isNullOrEmpty() }

fun resolveLocalLyricsEditorSeed(
    song: SongItem,
    sidecarLyrics: String?,
    sidecarTranslatedLyrics: String?,
    sidecarRomanizedLyrics: String?,
    embeddedLyrics: String?,
    embeddedTranslatedLyrics: String?,
    embeddedRomanizedLyrics: String?,
    hasOriginalSidecar: Boolean,
    hasTranslatedSidecar: Boolean,
    hasRomanizedSidecar: Boolean,
    hasEmbeddedLyrics: Boolean = false
): LyricsEditorSeed {
    val storedLyrics = resolveStoredLyricText(song.matchedLyric, song.originalLyric).orEmpty()
    val storedTranslatedLyrics = resolveStoredLyricText(
        song.matchedTranslatedLyric,
        song.originalTranslatedLyric
    ).orEmpty()
    val storedRomanizedLyrics = resolveStoredLyricText(
        song.matchedRomanizedLyric,
        song.originalRomanizedLyric
    ).orEmpty()
    val resolvedEmbeddedLyrics = embeddedLyrics ?: storedLyrics
    val resolvedEmbeddedTranslatedLyrics = embeddedTranslatedLyrics ?: storedTranslatedLyrics
    val resolvedEmbeddedRomanizedLyrics = embeddedRomanizedLyrics ?: storedRomanizedLyrics
    // 内容读取和存在性索引可能短暂不同步, 任意一类侧载内容都必须保留来源选择
    val hasSidecar = hasOriginalSidecar ||
        hasTranslatedSidecar ||
        hasRomanizedSidecar ||
        sidecarLyrics != null ||
        sidecarTranslatedLyrics != null ||
        sidecarRomanizedLyrics != null
    return LyricsEditorSeed(
        lyrics = if (hasOriginalSidecar) sidecarLyrics.orEmpty() else resolvedEmbeddedLyrics,
        translatedLyrics = if (hasTranslatedSidecar) {
            sidecarTranslatedLyrics.orEmpty()
        } else {
            resolvedEmbeddedTranslatedLyrics
        },
        romanizedLyrics = if (hasRomanizedSidecar) {
            sidecarRomanizedLyrics.orEmpty()
        } else {
            resolvedEmbeddedRomanizedLyrics
        },
        sidecarLyrics = sidecarLyrics ?: resolvedEmbeddedLyrics,
        sidecarTranslatedLyrics = sidecarTranslatedLyrics ?: resolvedEmbeddedTranslatedLyrics,
        sidecarRomanizedLyrics = sidecarRomanizedLyrics ?: resolvedEmbeddedRomanizedLyrics,
        embeddedLyrics = resolvedEmbeddedLyrics,
        embeddedTranslatedLyrics = resolvedEmbeddedTranslatedLyrics,
        embeddedRomanizedLyrics = resolvedEmbeddedRomanizedLyrics,
        hasSidecar = hasSidecar,
        hasEmbeddedLyrics = hasEmbeddedLyrics,
        source = if (hasSidecar) LyricsEditorSource.SIDECAR else LyricsEditorSource.EMBEDDED
    )
}

fun resolveStoredLyricText(
    currentLyric: String?,
    legacyLyric: String?
): String? {
    val storedLyric = if (currentLyric != null) currentLyric else legacyLyric
    return storedLyric?.let(::normalizeLegacyLrcTimestamps)
}

fun List<LyricEntry>.toEditableLyricsText(): String {
    if (isEmpty()) {
        return ""
    }
    // 有一行带逐字时间，读回来时整份都按逐字格式解析，普通行也要写成这种格式才不会丢
    val wordTimed = any { !it.words.isNullOrEmpty() }
    return joinToString("\n") { entry -> entry.onOneLine().let { if (wordTimed) it.toYrcText() else it.toLrcText() } }
}

/** 用来存下来再读，写法和给用户编辑的一样，读回来不会少行 */
fun List<LyricEntry>.toStoredLyricsText(): String = toEditableLyricsText()

/** 没有时间的续行读回来时会被丢掉，换成空格留在同一行；字数不变，逐字时间才对得上 */
private fun LyricEntry.onOneLine(): LyricEntry = copy(text = text.replace('\r', ' ').replace('\n', ' '))

fun resolvePreferredLyricContent(
    matchedLyric: String?,
    preferredNeteaseLyric: String,
    legacyLyric: String? = null
): String? {
    val storedLyric = resolveStoredLyricText(
        currentLyric = matchedLyric,
        legacyLyric = legacyLyric
    )
    if (storedLyric != null) {
        return storedLyric
    }
    return preferredNeteaseLyric.takeIf { it.isNotBlank() }
}

fun resolveLyricsEditorInitialText(
    matchedLyric: String?,
    preferredNeteaseLyric: String,
    displayedLyricsText: String,
    displayedHasWordTimedEntries: Boolean,
    fallbackLyricsText: String?,
    legacyLyric: String? = null
): String {
    resolveStoredLyricText(
        currentLyric = matchedLyric,
        legacyLyric = legacyLyric
    )?.let {
        return it
    }
    if (displayedHasWordTimedEntries) {
        return displayedLyricsText
    }
    return preferredNeteaseLyric.takeIf { it.isNotBlank() } ?: fallbackLyricsText ?: displayedLyricsText
}

fun resolveLyricsEditorSeed(
    song: SongItem,
    preparedLyrics: String? = null,
    preparedTranslatedLyrics: String? = null
): LyricsEditorSeed {
    return LyricsEditorSeed(
        lyrics = preparedLyrics ?: resolveStoredLyricText(
            currentLyric = song.matchedLyric,
            legacyLyric = song.originalLyric
        ).orEmpty(),
        translatedLyrics = preparedTranslatedLyrics ?: resolveStoredLyricText(
            currentLyric = song.matchedTranslatedLyric,
            legacyLyric = song.originalTranslatedLyric
        ).orEmpty(),
        romanizedLyrics = resolveStoredLyricText(
            currentLyric = song.matchedRomanizedLyric,
            legacyLyric = song.originalRomanizedLyric
        ).orEmpty(),
        embeddedLyrics = preparedLyrics ?: resolveStoredLyricText(
            currentLyric = song.matchedLyric,
            legacyLyric = song.originalLyric
        ).orEmpty(),
        embeddedTranslatedLyrics = preparedTranslatedLyrics ?: resolveStoredLyricText(
            currentLyric = song.matchedTranslatedLyric,
            legacyLyric = song.originalTranslatedLyric
        ).orEmpty(),
        embeddedRomanizedLyrics = resolveStoredLyricText(
            currentLyric = song.matchedRomanizedLyric,
            legacyLyric = song.originalRomanizedLyric
        ).orEmpty()
    )
}

private fun LyricEntry.toLrcText(): String {
    val minutes = startTimeMs / 60_000
    val seconds = (startTimeMs % 60_000) / 1_000
    val millis = (startTimeMs % 1_000) / 10
    // format 会跟着系统语言写出阿拉伯语、波斯语等的数字，车机和别的播放器认不出这样的时间
    return "[${minutes.twoDigits()}:${seconds.twoDigits()}.${millis.twoDigits()}]$text"
}

private fun Long.twoDigits(): String = toString().padStart(2, '0')

private fun LyricEntry.toYrcText(): String {
    val durationMs = (endTimeMs - startTimeMs).coerceAtLeast(0L)
    return buildString {
        append("[")
        append(startTimeMs)
        append(",")
        append(durationMs)
        append("]")
        if (words.isNullOrEmpty()) append(text)
        forEachTimedWord { word, start, end ->
            append("(")
            append(word.startTimeMs)
            append(",")
            append((word.endTimeMs - word.startTimeMs).coerceAtLeast(0L))
            append(",0)")
            append(text, start, end)
        }
    }
}

fun interface TimedWordAction {
    fun accept(word: WordTiming, start: Int, endExclusive: Int)
}

// 保留空词的时间标记，最后一个词接收未分配的文本，渲染和导出共用相同的 UTF-16 边界
fun LyricEntry.forEachTimedWord(action: TimedWordAction) {
    val timings = words.orEmpty()
    var cursor = 0
    timings.forEachIndexed { index, word ->
        val remaining = text.length - cursor
        val length = if (index == timings.lastIndex) remaining else word.charCount.coerceIn(0, remaining)
        val endExclusive = cursor + length
        action.accept(word, cursor, endExclusive)
        cursor = endExclusive
    }
}
