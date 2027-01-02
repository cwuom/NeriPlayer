package moe.ouom.neriplayer.kmp.lyrics

import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongDetails as FoundSong
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.engine.lyrics.LyricFinder
import moe.ouom.neriplayer.engine.lyrics.SubtitleReader
import moe.ouom.neriplayer.engine.lyrics.SubtitleTrack
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.net.string
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.lyrics.parser.exportedLrcShiftMs
import moe.ouom.neriplayer.lyrics.parser.hasRealLineTimes
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.toEditableLyricsText
import moe.ouom.neriplayer.lyrics.parser.toEnhancedLrcText
import moe.ouom.neriplayer.platform.completion.SongCompletionSources
import moe.ouom.neriplayer.platform.search.api.SearchApi

/** 在“歌词来源”里能选的偏好 */
data class LyricPreferences(
    /** 优先用哪家；null 表示跟着歌曲所在的平台走 */
    val source: LyricSource? = null,
    val prefersWordTimed: Boolean = true,
    /** 平台没有逐字歌词时，到 AMLL 找人工做的 */
    val usesAmll: Boolean = false,
    val usesSubtitles: Boolean = true,
    /** 哔哩哔哩字幕想要哪种语言，空着是自动 */
    val subtitleLanguage: String = "",
    /** 没有人工字幕时用自动生成的 */
    val usesAiSubtitles: Boolean = true
)

internal class LyricsRepository(
    private val database: Database,
    private val netease: NeteaseApi,
    private val bili: BiliApi,
    private val edits: SongEditStore,
    private val finder: LyricFinder = LyricFinder(NeteaseLyricSearch(netease))
) {
    var preferences = LyricPreferences()

    /** 自建服务器给的歌词，可能带逐字时间 */
    var serverLyrics: suspend (Song) -> List<LyricEntry> = { emptyList() }

    /** 模组自己的歌带的歌词，模组系统建好以后接上 */
    var modLyrics: suspend (Song) -> LyricTexts? = { null }

    /** 刚找过但哪里都没有的、没找全的歌，短时间内不再逐家去问 */
    private val asked = HashMap<String, Asked>()
    /** 播放的歌和预处理的歌会同时来找 */
    private val askedLock = Mutex()
    @Volatile
    private var networkBackAt = 0L

    /** 存下来的歌词变过几次，按歌词找歌时靠它知道要不要重新看一遍 */
    val cacheChanges = MutableStateFlow(0L)

    /** 断网时没问到的，联网以后马上就能再问 */
    fun networkReturned() { networkBackAt = now() }

    suspend fun load(song: Song, embedded: LyricTexts?): Lyrics = withContext(Dispatchers.Default) { load(song, embedded, edits.edit(song.key)) }

    private suspend fun load(song: Song, embedded: LyricTexts?, edit: SongEdit?): Lyrics {
        val lyrics = edited(song, edit) ?: original(song, embedded).let { found ->
            // 只补了译文或音译的，别的仍用平台的
            if (edit == null || (edit.translation == null && edit.romanization == null) || found.lines.isEmpty()) found
            else textsOf(found, edit).let { LyricsAssembler.fromText(it.lyric, song.durationMs, it.translation, it.romanization).copy(source = found.source) }
        }
        return lyrics.copy(offsetMs = edit?.lyricOffsetMs ?: 0)
    }

    /** 不管用户改没改过，平台上原本的歌词；[embedded] 是本机文件里带的，知道是从哪家下载来的就照那家算 */
    suspend fun original(song: Song, embedded: LyricTexts?): Lyrics {
        if (embedded != null && embedded.lyric.isNotBlank()) {
            val own = given(embedded.copy(source = embedded.source ?: LyricSource.FILE), song)
            if (own.lines.isNotEmpty()) return own
        }
        // 电台报的是台名，按台名找来的歌词只会是别的歌
        if (song.isStation) return Lyrics.EMPTY
        val wanted = preferences
        val key = cacheKey(song, wanted)
        val isGuest = song.platform == Platform.BILIBILI && !bili.isSignedIn()
        val saved = cached(key)
        if (saved != null && saved.isSettled(song, wanted, isGuest)) return saved.lyrics
        val tried = attempt(key, song, isGuest)
        if (askedLock.withLock { asked[tried] }?.isRecent() == true) return saved?.lyrics ?: Lyrics.EMPTY
        val beganAt = now()
        val fresh = try {
            fetch(song, wanted)
        } catch (error: NeriException) {
            return saved?.lyrics ?: throw error
        }
        if (fresh.lyrics.lines.isEmpty() || fresh.gap == LyricGap.FAILED) askedLock.withLock { asked[tried] = Asked(beganAt, fresh.gap == LyricGap.FAILED) }
        // 空结果不写进缓存，歌词以后可能会补上
        if (fresh.lyrics.lines.isEmpty() || saved != null && fresh.isWorseThan(saved, aim(song, wanted))) return saved?.lyrics ?: Lyrics.EMPTY
        save(key, fresh)
        return fresh.lyrics
    }

    /** 歌名改对了、登录以后都值得再找一次 */
    private fun attempt(key: String, song: Song, isGuest: Boolean): String = "$key|${song.title}|${song.artist}|$isGuest"

    /** 最近一次找 [song] 的歌词时有一步没读到，找出来是空的不代表真的没有 */
    suspend fun isUnanswered(song: Song): Boolean {
        val tried = attempt(cacheKey(song, preferences), song, song.platform == Platform.BILIBILI && !bili.isSignedIn())
        return askedLock.withLock { asked[tried] }?.isFailed == true
    }

    /** 最想要的来源；没有特别想要的就是空 */
    private fun aim(song: Song, wanted: LyricPreferences): LyricSource? =
        wanted.source ?: LyricSource.SUBTITLE.takeIf { song.platform == Platform.BILIBILI && wanted.usesSubtitles }

    private fun Found.isSettled(song: Song, wanted: LyricPreferences, isGuest: Boolean): Boolean = when (gap) {
        LyricGap.NONE -> true
        LyricGap.LOGIN -> isGuest
        LyricGap.FAILED -> false
        // 以前的版本没记，可能是当时没读到才顶上来的。字幕有没有缺一截也看不出来，重找一次
        null -> when (val aim = aim(song, wanted)) {
            null -> true
            LyricSource.SUBTITLE -> isGuest
            else -> lyrics.source == aim
        }
    }

    /** 这次没找全，手上的 [saved] 反而更好 */
    private fun Found.isWorseThan(saved: Found, aim: LyricSource?): Boolean = gap != LyricGap.NONE && saved.lyrics.source == aim &&
        (lyrics.source != aim || rank > saved.rank || rank == saved.rank && saved.lyrics.hasTranslation && !lyrics.hasTranslation)

    private fun Asked.isRecent(): Boolean =
        if (isFailed) atMs > networkBackAt && now() - atMs < RETRY_MS else now() - atMs < MISSING_TTL_MS

    suspend fun search(song: Song, keyword: String, sources: Set<LyricSource>): List<EditableLyricMatchCandidate> = withContext(Dispatchers.Default) {
        finder.search(request(song).copy(keyword = keyword, sources = sources.mapNotNull { it.matchSource }.toSet())).map { it.candidate }
    }

    /** 和安卓同一套打分，批量补全用 */
    suspend fun match(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch> = finder.search(request)

    /** 批量补全歌曲信息时，到哪里找歌和歌词 */
    val songs: SongCompletionSources get() = finder.songs

    /** 手上已经有的歌词：改过的、旁边的 [sidecar] 文件，或者以前取过的。不联网，没有时返回空 */
    suspend fun saved(song: Song, sidecar: String?): LyricTexts? = withContext(Dispatchers.Default) {
        val edit = edits.edit(song.key)
        val lyrics = edited(song, edit) ?: sidecar?.takeIf { it.isNotBlank() }?.let { given(LyricTexts(it, source = LyricSource.FILE), song) } ?: cached(cacheKey(song, preferences))?.lyrics
        lyrics?.takeIf { it.lines.isNotEmpty() }?.let { textsOf(it, edit) }
    }

    /** 编辑器里的原文；已经改过的给改过的 */
    suspend fun texts(song: Song, embedded: LyricTexts?): LyricTexts = withContext(Dispatchers.Default) {
        val edit = edits.edit(song.key)
        val lyrics = load(song, embedded, edit)
        val texts = textsOf(lyrics, edit)
        val isFromFile = embedded != null && embedded.lyric.isNotBlank() && lyrics.source == (embedded.source ?: LyricSource.FILE)
        if (!isFromFile || lyrics.isEdited) texts else texts.keeping(embedded, edit, lyrics)
    }

    /** 显示用的那份去掉了制作信息和没对上的译文，时间也只留两位小数。没改过的几栏照文件里的给，写回去时才不会少东西 */
    private fun LyricTexts.keeping(file: LyricTexts, edit: SongEdit?, lyrics: Lyrics): LyricTexts {
        // 译文和音译夹在原文里的要分开给，这时原文不能照抄；TTML 也没法直接改
        val isMixed = lyrics.hasTranslation && file.translation.isBlank() && edit?.translation == null ||
            lyrics.hasRomanized && file.romanization.isBlank() && edit?.romanization == null
        return copy(
            lyric = if (isMixed || "<tt" in file.lyric) lyric else file.lyric,
            translation = if (edit?.translation != null || file.translation.isBlank()) translation else file.translation,
            romanization = if (edit?.romanization != null || file.romanization.isBlank()) romanization else file.romanization
        )
    }

    /** 给模组看的。用户填的音译没有时间时，给配好时间的那份，一行都没配上就是空的 */
    suspend fun timedTexts(song: Song): LyricTexts = withContext(Dispatchers.Default) {
        val edit = edits.edit(song.key)
        val lyrics = load(song, null, edit)
        val texts = textsOf(lyrics, edit)
        val untimed = texts.romanization.isNotBlank() && parseNeteaseLyricsAuto(texts.romanization).isEmpty()
        if (lyrics.isSynced && untimed) texts.copy(romanization = textOf(lyrics) { it.romanized }) else texts
    }

    private fun textsOf(lyrics: Lyrics, edit: SongEdit?) = LyricTexts(
        lyric = edit?.lyric ?: textOf(lyrics) { it.text },
        translation = edit?.translation ?: if (lyrics.hasTranslation) textOf(lyrics) { it.translation } else "",
        romanization = edit?.romanization ?: if (lyrics.hasRomanized) textOf(lyrics) { it.romanized } else "",
        source = lyrics.source
    )

    private fun cacheKey(song: Song, wanted: LyricPreferences): String =
        "${song.key}|${wanted.source}|${wanted.prefersWordTimed}|${wanted.usesAmll}|${wanted.usesSubtitles}" +
            if (song.platform == Platform.BILIBILI && wanted.usesSubtitles) "|${wanted.subtitleLanguage}|${wanted.usesAiSubtitles}" else ""

    /** 以前没记来历的、别的设备同步来的，只分得出是不是 QQ 音乐 */
    fun sourceOf(edit: SongEdit): LyricSource = LyricSource.entries.firstOrNull { it.name == edit.lyricOrigin }
        ?: if (edit.lyricSource == MusicPlatform.QQ_MUSIC.name) LyricSource.QQ else LyricSource.NETEASE

    private fun edited(song: Song, edit: SongEdit?): Lyrics? {
        val text = edit?.lyric ?: return null
        val source = sourceOf(edit)
        // 用户清空了歌词，就是不想看到它
        if (text.isBlank()) return Lyrics(source = source, isEdited = true)
        val lyrics = given(LyricTexts(text, edit.translation.orEmpty(), edit.romanization.orEmpty(), source), song)
        return lyrics.takeIf { it.lines.isNotEmpty() }?.copy(isEdited = true)
    }

    /**
     * 文件里的，或者用户自己填的。安卓导出的 LRC 时间已经提前过，解析时会先还原，和译文才对得上。
     * 网易云和 QQ 音乐的播放时会再照默认提前；别的来源默认不提前，要按文件里写的时间显示
     */
    private fun given(texts: LyricTexts, song: Song): Lyrics {
        val lyrics = LyricsAssembler.fromText(texts.lyric, song.durationMs, texts.translation, texts.romanization).copy(source = texts.source)
        val isAdvancedLater = texts.source == LyricSource.NETEASE || texts.source == LyricSource.QQ
        return if (isAdvancedLater) lyrics else lyrics.earlier(exportedLrcShiftMs(texts.lyric))
    }

    private suspend fun fetch(song: Song, wanted: LyricPreferences): Found {
        val failures = finder.failures
        var gap = LyricGap.NONE
        var rank = 0
        wanted.source?.let { source ->
            val picked = if (source == LyricSource.NETEASE && song.platform == Platform.NETEASE) fromNetease(song.id)
            else source.matchSource?.let { matched(song, wanted, listOf(it)) }
            if (picked != null && picked.lines.isNotEmpty()) return Found(picked, gap)
            if (finder.failures != failures) gap = LyricGap.FAILED
        }
        val lyrics = when (song.platform) {
            Platform.NETEASE -> fromNetease(song.id)
            Platform.SUBSONIC -> {
                val lines = runCatchingApi { serverLyrics(song) }
                if (lines == null) gap = LyricGap.FAILED
                lines?.let { LyricsAssembler.assemble(it, emptyList()).copy(isSynced = it.hasRealLineTimes(), source = LyricSource.SERVER) }
            }
            Platform.BILIBILI -> if (wanted.usesSubtitles) {
                val found = subtitles(song, wanted)
                gap = maxOf(gap, found.gap ?: gap)
                rank = found.rank
                found.lyrics
            } else null
            Platform.MOD -> modLyrics(song)?.let { LyricsAssembler.fromText(it.lyric, song.durationMs, it.translation, it.romanization).copy(source = LyricSource.MOD) }
            else -> null
        }?.takeIf { it.lines.isNotEmpty() }
        if (lyrics != null && (lyrics.hasWordTiming || !wanted.prefersWordTimed || !wanted.usesAmll || lyrics.source == LyricSource.SUBTITLE)) return Found(lyrics, gap, rank)
        if (wanted.usesAmll) {
            runCatchingApi { finder.wordTimed(song.title, song.artist, song.durationMs) }
                ?.let { LyricsAssembler.fromText(it, song.durationMs).copy(source = LyricSource.AMLL) }
                ?.takeIf { it.lines.isNotEmpty() }?.let { return Found(it, gap) }
        }
        if (lyrics != null) return Found(lyrics, gap)
        // 网易云自己的歌没有歌词多半是纯音乐，不去别家找，免得配错
        if (song.platform != Platform.NETEASE) matched(song, wanted, LyricFinder.AUTOMATIC_ORDER)?.let { return Found(it, gap) }
        return Found(Lyrics.EMPTY, if (finder.failures != failures) LyricGap.FAILED else gap)
    }

    private suspend fun fromNetease(id: String): Lyrics = LyricsAssembler.fromNetease(netease.lyrics(id)).copy(source = LyricSource.NETEASE)

    private val subtitleReader = SubtitleReader { url -> runCatchingApi { bili.subtitleText(url) } }

    /** 这个视频带的字幕；没登录或者没有时为空 */
    suspend fun subtitleTracks(song: Song): List<SubtitleTrack> = withContext(Dispatchers.Default) {
        if (song.platform == Platform.BILIBILI) bili.subtitles(song)?.let(subtitleReader::tracks).orEmpty() else emptyList()
    }

    private suspend fun subtitles(song: Song, wanted: LyricPreferences): Found {
        if (!bili.isSignedIn()) return Found(Lyrics.EMPTY, LyricGap.LOGIN)
        val read = runCatchingApi { bili.subtitles(song)?.let { subtitleReader.read(it, wanted.subtitleLanguage, wanted.usesAiSubtitles) } }
            ?: return Found(Lyrics.EMPTY, LyricGap.FAILED)
        val lyrics = LyricsAssembler.assemble(read.lines, read.translation).copy(source = LyricSource.SUBTITLE)
        return Found(lyrics, if (read.isWhole) LyricGap.NONE else LyricGap.FAILED, read.rank)
    }

    private suspend fun matched(song: Song, wanted: LyricPreferences, sources: List<EditableLyricMatchSource>): Lyrics? {
        val found = finder.best(request(song).copy(preferWordTimed = wanted.prefersWordTimed), sources)?.candidate ?: return null
        return LyricsAssembler.fromText(found.lyrics, song.durationMs, found.translatedLyrics).copy(source = found.source.lyricSource).takeIf { it.lines.isNotEmpty() }
    }

    private fun request(song: Song) = EditableLyricMatchRequest(
        keyword = listOf(song.title, song.artist).filter { it.isNotBlank() }.joinToString(" "),
        trackName = song.title, artistName = song.artist, albumName = song.album, durationMs = song.durationMs,
        preferWordTimed = preferences.prefersWordTimed
    )

    /** 存下来的歌词一共占多少字节 */
    suspend fun cachedBytes(): Long = database.use { queryOne("SELECT COALESCE(SUM(LENGTH(CAST(payload AS BLOB))), 0) FROM lyrics_cache") { it.getLong(0) } } ?: 0

    suspend fun clearCache() {
        askedLock.withLock { asked.clear() }
        database.transaction { execute("DELETE FROM lyrics_cache") }
        cacheChanges.update { it + 1 }
    }

    private suspend fun cached(key: String): Found? {
        val payload = database.use {
            queryOne("SELECT payload FROM lyrics_cache WHERE song_key = ?", key) { it.getText(0) }
        } ?: return null
        return runCatching {
            val stored = parseJsonObject(payload)
            Found(
                LenientJson.decodeFromJsonElement(Lyrics.serializer(), stored), LyricGap.entries.firstOrNull { it.name == stored.string(GAP_FIELD) },
                stored.string(RANK_FIELD)?.toIntOrNull() ?: 0
            )
        }.getOrNull()
    }

    private suspend fun save(key: String, found: Found) {
        // 旧版本不认识多出来的这两项，照样能读
        val lyrics = LenientJson.encodeToJsonElement(Lyrics.serializer(), found.lyrics).jsonObject
        val payload = JsonObject(lyrics + (GAP_FIELD to JsonPrimitive(found.gap?.name)) + (RANK_FIELD to JsonPrimitive(found.rank))).toString()
        database.transaction {
            execute("INSERT OR REPLACE INTO lyrics_cache(song_key, payload, saved_at) VALUES (?, ?, ?)", key, payload, now())
            execute(
                "DELETE FROM lyrics_cache WHERE song_key IN " +
                    "(SELECT song_key FROM lyrics_cache ORDER BY saved_at DESC LIMIT -1 OFFSET ?)",
                MAX_CACHED
            )
        }
        cacheChanges.update { it + 1 }
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    private companion object {
        const val MAX_CACHED = 2_000
        const val MISSING_TTL_MS = 10 * 60_000L
        const val RETRY_MS = 60_000L
        const val GAP_FIELD = "gap"
        const val RANK_FIELD = "rank"
    }
}

/** 找歌词时缺了哪一步，后面的更要紧 */
private enum class LyricGap { NONE, LOGIN, FAILED }

/** [gap] 为空是以前的版本存下的，说不准。[rank] 是用了第几合适的字幕，0 是最该用的，以前的版本没记也当成 0 */
private class Found(val lyrics: Lyrics, val gap: LyricGap?, val rank: Int = 0)

private class Asked(val atMs: Long, val isFailed: Boolean)

/** 编辑器里的三段文字，也用来装文件里带的。[source] 是哪来的，不知道时为空 */
data class LyricTexts(val lyric: String, val translation: String = "", val romanization: String = "", val source: LyricSource? = null)

/** 还原成带时间的文本；只有原文带逐字时间 */
private fun textOf(lyrics: Lyrics, part: (LyricLine) -> String?): String {
    if (!lyrics.isSynced) return lyrics.lines.mapNotNull(part).joinToString("\n")
    return entriesOf(lyrics, part).toEditableLyricsText()
}

private fun entriesOf(lyrics: Lyrics, part: (LyricLine) -> String?): List<LyricEntry> = lyrics.lines.mapNotNull { line ->
    val text = part(line) ?: return@mapNotNull null
    val words = line.words.takeIf { text == line.text }?.map { WordTiming(it.startMs, it.endMs, it.text.length) }
    LyricEntry(text = text, startTimeMs = line.startMs, endTimeMs = line.endMs, words = words?.ifEmpty { null })
}

/** 整首导出成别的播放器也认得的逐字 LRC，没有逐字时间时为空。[offsetMs] 是正在用的提前量，写进时间里 */
internal fun wordTimedLrc(lyrics: Lyrics, offsetMs: Long): String? =
    if (lyrics.hasWordTiming) entriesOf(lyrics) { it.text }.toEnhancedLrcText(offsetMs) else null

internal val LyricSource.matchSource: EditableLyricMatchSource?
    get() = when (this) {
        LyricSource.NETEASE -> EditableLyricMatchSource.CLOUD_MUSIC
        LyricSource.KUGOU -> EditableLyricMatchSource.KUGOU
        LyricSource.QQ -> EditableLyricMatchSource.QQ_MUSIC
        LyricSource.LRCLIB -> EditableLyricMatchSource.LRCLIB
        LyricSource.AMLL -> EditableLyricMatchSource.AMLL_TTML
        LyricSource.SUBTITLE, LyricSource.SERVER, LyricSource.FILE, LyricSource.ROOM, LyricSource.MOD -> null
    }

internal val EditableLyricMatchSource.lyricSource: LyricSource
    get() = when (this) {
        EditableLyricMatchSource.KUGOU -> LyricSource.KUGOU
        EditableLyricMatchSource.QQ_MUSIC -> LyricSource.QQ
        EditableLyricMatchSource.LRCLIB -> LyricSource.LRCLIB
        EditableLyricMatchSource.AMLL_TTML -> LyricSource.AMLL
        EditableLyricMatchSource.CLOUD_MUSIC, EditableLyricMatchSource.YOUTUBE_MUSIC -> LyricSource.NETEASE
    }

/** 让安卓的匹配代码用这边的网易云接口 */
internal class NeteaseLyricSearch(private val netease: NeteaseApi) : SearchApi {
    private val seen = LinkedHashMap<String, Song>()
    private val lock = Mutex()

    override suspend fun search(keyword: String, page: Int): List<SongSearchInfo> =
        netease.search(keyword, SearchKind.SONGS, (page - 1).coerceAtLeast(0)).songs.also { remember(it) }.map { song ->
            SongSearchInfo(
                id = song.id, songName = song.title, singer = song.artist.replace(" / ", "/"),
                duration = (song.durationMs / 1000).let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" },
                source = MusicPlatform.CLOUD_MUSIC, albumName = song.album, coverUrl = song.coverUrl
            )
        }

    /** 歌词接口不带歌名和歌手，先记着搜到的。整张歌单一起补时，十首歌会同时在搜 */
    private suspend fun remember(songs: List<Song>) = lock.withLock {
        songs.forEach { seen[it.id] = it }
        while (seen.size > MAX_SEEN) seen.remove(seen.keys.first())
    }

    override suspend fun getSongInfo(id: String): FoundSong {
        val raw = netease.lyrics(id)
        val song = lock.withLock { seen[id] } ?: id.toLongOrNull()?.let { netease.songDetails(listOf(it)).firstOrNull() }
        return FoundSong(
            id = id, songName = song?.title.orEmpty(), singer = song?.artist.orEmpty().replace(" / ", "/"), album = song?.album.orEmpty(), coverUrl = song?.coverUrl,
            lyric = raw.wordByWord?.takeIf(String::isNotBlank) ?: raw.lrc,
            translatedLyric = raw.wordTranslation?.takeIf(String::isNotBlank) ?: raw.translation
        )
    }

    private companion object { const val MAX_SEEN = 2_000 }
}

/** 存歌词时用的是歌曲标识加上各项偏好，这里只取前面的歌曲标识 */
internal fun songKeyOfCachedLyrics(row: String): String = LYRIC_CHOICES.find(row)?.let { row.substring(0, it.range.first) } ?: row

private val LYRIC_CHOICES = Regex("""\|(?:null|[A-Z]+)(?:\|(?:true|false)){3}(?:\|[^|]*\|(?:true|false))?$""")
