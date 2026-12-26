package moe.ouom.neriplayer.lyrics.parser

import java.lang.ref.WeakReference
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

// 快读、后台校正和播放服务会先后解析同一份原文，只复用仍在使用的只读时间轴
fun parsePlaybackLyricTimeline(text: String): List<LyricEntry> {
    RecentTimelines.find(text)?.let { return it }
    // 解析放在锁外，长歌词不能挡住下一首歌的读取
    val lines = parseNeteaseLyricsAuto(text)
    return if (lines.isEmpty()) lines else RecentTimelines.publish(text, lines)
}

/** 解析音译；网上的罗马音常常只有文字，这时借用 [original] 的时间 */
fun parsePhoneticTimeline(text: String, original: List<LyricEntry>): List<LyricEntry> =
    parsePlaybackLyricTimeline(text).ifEmpty { timePlainPhonetic(text, original) }

private object RecentTimelines {
    // 原文、翻译和音译各一份
    private const val CAPACITY = 3
    private class Entry(raw: String, result: List<LyricEntry>) {
        val text = WeakReference(raw)
        val lines = WeakReference(result)
    }

    private val entries = ArrayDeque<Entry>(CAPACITY)

    @Synchronized
    fun find(text: String): List<LyricEntry>? {
        for (entry in entries) {
            if (entry.text.get() == text) entry.lines.get()?.let { return it }
        }
        return null
    }

    @Synchronized
    fun publish(text: String, lines: List<LyricEntry>): List<LyricEntry> {
        find(text)?.let { return it }
        if (entries.size == CAPACITY) entries.removeFirst()
        entries.addLast(Entry(text, lines))
        return lines
    }
}
