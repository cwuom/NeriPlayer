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
    return joinToString("\n") { entry ->
        if (entry.words.isNullOrEmpty()) {
            entry.toLrcText()
        } else {
            entry.toYrcText()
        }
    }
}

/** 用来存下来再读：只要有一行带逐字时间，读的时候就只认逐字格式的行，所以没有字的行也写成那种行头 */
fun List<LyricEntry>.toStoredLyricsText(): String =
    if (none { !it.words.isNullOrEmpty() }) toEditableLyricsText() else joinToString("\n") { it.toYrcText() }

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
    return "[%02d:%02d.%02d]%s".format(minutes, seconds, millis, text)
}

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
