package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.lyrics.LyricIndexFile
import moe.ouom.neriplayer.kmp.lyrics.LyricPreferences
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.lyrics.LyricsAssembler
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.lyrics.lyricSource
import moe.ouom.neriplayer.kmp.lyrics.wordTimedLrc
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded

/** 从别家找到的一份歌词 */
data class LyricMatch(
    val source: LyricSource,
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUrl: String?,
    val lyric: String,
    val translation: String?,
    /** 解析好的内容，用来预览和显示有没有逐字、译文 */
    val preview: Lyrics
)

/** 视频带的一条字幕。[language] 可以直接当偏好用 */
data class SubtitleChoice(val language: String, val name: String, val isAiGenerated: Boolean)

/** 歌词的读取、来源偏好、手动匹配和编辑 */
class SongLyrics internal constructor(
    private val repository: LyricsRepository,
    private val edits: SongEditStore,
    /** 跟着别人听的歌，用房间里传来的那份 */
    private val fromRoom: suspend (Song) -> Lyrics? = { null },
    /** 模组改写显示出来的样子 */
    private val change: suspend (Song, Lyrics) -> Lyrics = { _, lyrics -> lyrics },
    /** 按歌词找歌用的索引，跟着缓存的歌词一起算占用、一起清除 */
    private val index: LyricIndexFile? = null
) {
    fun setPreferences(preferences: LyricPreferences) { repository.preferences = preferences }

    /** 断网时没问到的歌词，联网以后不用再等，马上就能再找 */
    fun networkReturned() = repository.networkReturned()

    /** [embedded] 是本机文件里自带的歌词 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun load(song: Song, embedded: LyricTexts?): Lyrics = guarded { fromRoom(song) ?: shown(song, embedded) }

    /** 刚找过、找出来是空的，但途中有一步没读到，以后还值得再找 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun isUnanswered(song: Song): Boolean = guarded { repository.isUnanswered(song) }

    /** 不看房间里传来的 */
    internal suspend fun shown(song: Song, embedded: LyricTexts?): Lyrics = change(song, repository.load(song, embedded))

    @Throws(NeriException::class, CancellationException::class)
    suspend fun search(song: Song, keyword: String, sources: Set<LyricSource>): List<LyricMatch> = guarded {
        withContext(Dispatchers.Default) { repository.search(song, keyword, sources).map { it.toMatch() }.filter { it.preview.lines.isNotEmpty() } }
    }

    /** 哔哩哔哩的视频带了哪些字幕；没登录、没有字幕、不是视频时都是空的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun subtitles(song: Song): List<SubtitleChoice> = guarded {
        repository.subtitleTracks(song).map { SubtitleChoice(it.language, it.name, it.isAiGenerated) }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun texts(song: Song, embedded: LyricTexts?): LyricTexts = guarded { repository.texts(song, embedded) }

    /** 用找到的这份替换掉现在的歌词 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun use(song: Song, match: LyricMatch) {
        change(song) {
            it.copy(
                lyric = match.lyric, translation = match.translation.orEmpty(), romanization = null,
                lyricSource = match.source.syncName, lyricSongId = match.id.takeIf { match.source.syncName != null }, lyricOrigin = match.source.name
            )
        }
    }

    /**
     * 从 [LyricTexts.source] 看出是照哪家的改的，默认提前多少不变。
     *
     * [opened] 是打开编辑器时的样子：没动过的那几栏，这期间别的设备可能同步来了新的，照新的留着。返回最后存下的
     */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun save(song: Song, texts: LyricTexts, opened: LyricTexts? = null): LyricTexts {
        val saved = change(song) {
            // 原文留的是这期间新来的那份。那份没有音译时也不能补回旧的，两份词对不上
            val isNewer = texts.lyric == opened?.lyric && it.lyric != null && it.lyric != opened.lyric
            fun kept(now: String?, shown: String) = now ?: if (isNewer) "" else shown
            it.copy(
                lyric = if (texts.lyric == opened?.lyric) it.lyric ?: texts.lyric else texts.lyric,
                translation = if (texts.translation == opened?.translation) kept(it.translation, texts.translation) else texts.translation,
                romanization = if (texts.romanization == opened?.romanization) kept(it.romanization, texts.romanization) else texts.romanization,
                // 词一样也可能是换成了别家的，留着存好的那份就用它的来历
                lyricOrigin = if (it.lyric != null && texts.lyric == opened?.lyric) it.lyricOrigin else texts.source?.name ?: it.lyricOrigin
            )
        }
        return LyricTexts(saved.lyric.orEmpty(), saved.translation.orEmpty(), saved.romanization.orEmpty(), repository.sourceOf(saved))
    }

    /** 恢复成平台原本的歌词 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun reset(song: Song) {
        change(song) { it.copy(lyric = null, translation = null, romanization = null, lyricSource = null, lyricSongId = null, lyricOrigin = null) }
    }

    /** 只对这一首歌提前或推后 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun setOffset(song: Song, offsetMs: Long) {
        change(song) { it.copy(lyricOffsetMs = offsetMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)) }
    }

    /** 整首导出成逐字 LRC，没有逐字时间时为空。[offsetMs] 是正在用的提前量 */
    fun lrcFile(lyrics: Lyrics, offsetMs: Long): String? = wordTimedLrc(lyrics, offsetMs)

    @Throws(NeriException::class, CancellationException::class)
    suspend fun cachedBytes(): Long = guarded { repository.cachedBytes() + withContext(Dispatchers.Default) { index?.bytes() ?: 0L } }

    /** 只清从网上取来的，自己改过或选过的不动 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun clearCache() = guarded {
        repository.clearCache()
        withContext(Dispatchers.Default) { index?.clear() }
    }

    /** 照写的那一刻存着的改，读和写之间同步来的不会被盖掉 */
    private suspend fun change(song: Song, transform: (SongEdit) -> SongEdit): SongEdit = guarded {
        val before = edits.edit(song.key) ?: SongEdit()
        var after = transform(before)
        if (after != before) edits.saveAll(listOf(song)) { _, stored -> transform(stored?.edit ?: SongEdit()).also { after = it } }
        after
    }

    private fun EditableLyricMatchCandidate.toMatch() = LyricMatch(
        source = source.lyricSource, id = id, title = title, artist = artist, album = album.orEmpty(), durationMs = durationMs,
        coverUrl = coverUrl, lyric = lyrics, translation = translatedLyrics?.takeIf { it.isNotBlank() },
        preview = LyricsAssembler.fromText(lyrics, durationMs, translatedLyrics)
    )

    private companion object { const val MAX_OFFSET_MS = 5_000L }
}

/** 同步里只认得这两家，和安卓一样 */
internal val LyricSource.syncName: String?
    get() = when (this) {
        LyricSource.NETEASE -> MusicPlatform.CLOUD_MUSIC.name
        LyricSource.QQ -> MusicPlatform.QQ_MUSIC.name
        else -> null
    }
