package moe.ouom.neriplayer.core.player.lyrics

import java.util.concurrent.atomic.AtomicReference
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_KUGOU_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_LRCLIB_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.lyrics.offset.resolveEffectiveLyricOffsetMs

/** 各歌词来源的默认偏移，作为一组不可变值读写 */
internal data class LyricSourceDefaultOffsets(
    val cloudMusicMs: Long = DEFAULT_CLOUD_MUSIC_LYRIC_OFFSET_MS,
    val qqMusicMs: Long = DEFAULT_QQ_MUSIC_LYRIC_OFFSET_MS,
    val kugouMs: Long = DEFAULT_KUGOU_LYRIC_OFFSET_MS,
    val lrclibMs: Long = DEFAULT_LRCLIB_LYRIC_OFFSET_MS,
    val amllTtmlMs: Long = DEFAULT_AMLL_TTML_LYRIC_OFFSET_MS,
    val biliCcSubtitleMs: Long = DEFAULT_BILI_CC_SUBTITLE_LYRIC_OFFSET_MS,
) {
    /** 歌曲自己的偏移加上歌词来源的默认偏移；[resolvedSource] 是这份歌词实际来自哪里 */
    fun effectiveFor(song: SongItem, resolvedSource: LyricSourcePreference?, isBiliCcSubtitleLyrics: Boolean): Long =
        resolveEffectiveLyricOffsetMs(
            lyricSource = song.matchedLyricSource,
            cloudMusicDefaultOffsetMs = cloudMusicMs,
            qqMusicDefaultOffsetMs = qqMusicMs,
            userLyricOffsetMs = song.userLyricOffsetMs,
            kugouDefaultOffsetMs = kugouMs,
            lrclibDefaultOffsetMs = lrclibMs,
            amllTtmlDefaultOffsetMs = amllTtmlMs,
            preferredLyricSource = resolvedSource,
            biliCcSubtitleDefaultOffsetMs = biliCcSubtitleMs,
            isBiliCcSubtitleLyrics = isBiliCcSubtitleLyrics
        )
}

/**
 * 各来源的设置收集器在不同 IO 线程上各自更新一个字段，启动时会同时首发；
 * 用 CAS 替换整组值，避免先读后写互相覆盖，读者也总能拿到最新发布的一组值
 */
internal class LyricSourceDefaultOffsetsOwner {
    private val state = AtomicReference(LyricSourceDefaultOffsets())

    val current: LyricSourceDefaultOffsets
        get() = state.get()

    fun update(transform: (LyricSourceDefaultOffsets) -> LyricSourceDefaultOffsets) {
        state.updateAndGet(transform)
    }
}
