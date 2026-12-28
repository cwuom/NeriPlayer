package moe.ouom.neriplayer.data.model.sync

import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 同一段歌词会同时出现在曲库、登记表、账本和远端归档里，匹配歌词与原词通常也相同。
 * 这里让它们共用一个字符串实例，大曲库同步时内存只随不重复的正文增长。
 */
object SyncLyricTexts {
    internal const val MIN_SHARED_LENGTH = 64
    private val texts = WeakHashMap<String, WeakReference<String>>()

    fun share(text: String?): String? {
        if (text == null || text.length < MIN_SHARED_LENGTH) return text
        return synchronized(texts) {
            texts[text]?.get() ?: text.also { texts[it] = WeakReference(it) }
        }
    }

    fun share(song: SyncSong): SyncSong = map(song, ::share)

    inline fun map(song: SyncSong, transform: (String?) -> String?): SyncSong {
        val matched = transform(song.matchedLyric)
        val translated = transform(song.matchedTranslatedLyric)
        val romanized = transform(song.matchedRomanizedLyric)
        val original = transform(song.originalLyric)
        val originalTranslated = transform(song.originalTranslatedLyric)
        val originalRomanized = transform(song.originalRomanizedLyric)
        val unchanged = matched === song.matchedLyric && translated === song.matchedTranslatedLyric &&
            romanized === song.matchedRomanizedLyric && original === song.originalLyric &&
            originalTranslated === song.originalTranslatedLyric && originalRomanized === song.originalRomanizedLyric
        if (unchanged) return song
        return song.copy(
            matchedLyric = matched, matchedTranslatedLyric = translated, matchedRomanizedLyric = romanized,
            originalLyric = original, originalTranslatedLyric = originalTranslated, originalRomanizedLyric = originalRomanized
        )
    }
}
