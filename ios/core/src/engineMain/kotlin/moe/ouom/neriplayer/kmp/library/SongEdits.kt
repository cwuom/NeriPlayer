package moe.ouom.neriplayer.kmp.library

import androidx.sqlite.SQLiteStatement
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.nextLyricSyncRevision
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson

/** 用户对一首歌做的改动，null 表示没改过 */
@Serializable
data class SongEdit(
    val title: String? = null,
    val artist: String? = null,
    val coverUrl: String? = null,
    /** 原文；LRC、逐字格式和没有时间的纯文本都可以 */
    val lyric: String? = null,
    val translation: String? = null,
    val romanization: String? = null,
    /** 歌词整体提前多少毫秒，负数是推后；叠加在来源的默认偏移上 */
    val lyricOffsetMs: Long = 0,
    /** 手动换过歌词时记下出处，名字和安卓一致 */
    val lyricSource: String? = null,
    val lyricSongId: String? = null,
    /** 这份歌词最早是哪来的，默认提前多少跟着它走。同步里没有这一项，只在本机 */
    val lyricOrigin: String? = null
) {
    val hasLyrics: Boolean get() = lyric != null || translation != null || romanization != null
    val hasInfo: Boolean get() = title != null || artist != null || coverUrl != null

    internal fun sameLyrics(other: SongEdit): Boolean = lyric == other.lyric && translation == other.translation &&
        romanization == other.romanization && lyricSource == other.lyricSource && lyricSongId == other.lyricSongId

    /** 从别处收来的改动不知道歌词的来历，词没变就沿用本机记着的。那边说了是换成哪家的，就照那边的 */
    internal fun withOriginOf(mine: SongEdit?): SongEdit {
        val isSame = mine != null && lyric != null && lyric == mine.lyric && (lyricSource == null || lyricSource == mine.lyricSource)
        return if (isSame) copy(lyricOrigin = mine.lyricOrigin) else this
    }
}

/** 能单独恢复原样的几处。歌词有版本号，不在里面 */
@Serializable
internal enum class EditedPart(val isIn: (SongEdit) -> Boolean) {
    TITLE({ it.title != null }), ARTIST({ it.artist != null }), COVER({ it.coverUrl != null }), OFFSET({ it.lyricOffsetMs != 0L })
}

/** 连同改动前的样子一起存，恢复原样和同步都要用 */
@Serializable
internal data class StoredEdit(
    val edit: SongEdit,
    val title: String,
    val artist: String,
    val coverUrl: String? = null,
    /** 歌词每改一次就变大，几台设备都改过时以大的为准 */
    val lyricRevision: Long = 0,
    /** 在这台设备上改过又恢复原样的，和从来没改过的不一样 */
    val cleared: Set<EditedPart> = emptySet()
) {
    /** 看起来和没改过的一样 */
    val isUntouched: Boolean get() = edit == SongEdit() && lyricRevision <= 0L

    /** 没有要存的。自己恢复原样的不算：不记着的话，恢复备份以后第一次同步分不出它和没改过的，云端的旧名字又会回来 */
    val isBlank: Boolean get() = isUntouched && cleared.isEmpty()

    fun applyTo(song: Song): Song = song.copy(
        title = edit.title ?: title, artist = edit.artist ?: artist, coverUrl = edit.coverUrl ?: coverUrl
    )

    /** 平台给的歌曲信息可能更新过，没改的部分跟着平台走 */
    fun applyToFresh(song: Song): Song = song.copy(
        title = edit.title ?: song.title, artist = edit.artist ?: song.artist, coverUrl = edit.coverUrl ?: song.coverUrl
    )

    fun applyTo(sync: SyncSong): SyncSong {
        val described = sync.copy(
            name = title, artist = artist, coverUrl = coverUrl?.takeIf { it.startsWith("http") } ?: sync.coverUrl,
            customName = edit.title, customArtist = edit.artist,
            // 自己选的图片只在本机，别的设备打不开
            customCoverUrl = edit.coverUrl?.takeIf { it.startsWith("http") },
            originalName = sync.originalName ?: title.takeIf { edit.hasInfo },
            originalArtist = sync.originalArtist ?: artist.takeIf { edit.hasInfo },
            originalCoverUrl = sync.originalCoverUrl ?: coverUrl?.takeIf { edit.hasInfo && it.startsWith("http") },
            userLyricOffsetMs = edit.lyricOffsetMs
        )
        if (lyricRevision <= 0L) return described
        return described.copy(
            matchedLyric = edit.lyric, matchedTranslatedLyric = edit.translation, matchedRomanizedLyric = edit.romanization,
            matchedLyricSource = edit.lyricSource, matchedSongId = edit.lyricSongId,
            lyricSyncEdited = edit.hasLyrics, lyricSyncRevision = lyricRevision
        )
    }

    /** 哪边的歌词新，由和安卓共用的规则定；歌名、封面和偏移没有版本号，保持本机的 */
    fun withLatestLyrics(sync: SyncSong, song: Song): StoredEdit {
        val mine = applyTo(sync)
        val latest = SyncSongLyricMergePolicy.merge(mine, listOf(mine, sync))
        if (latest.lyricSyncRevision <= 0L) return this
        val lyrics = from(latest, song)?.edit ?: return this
        return copy(
            edit = edit.copy(
                lyric = lyrics.lyric, translation = lyrics.translation, romanization = lyrics.romanization,
                lyricSource = lyrics.lyricSource, lyricSongId = lyrics.lyricSongId, lyricOrigin = null
            ).withOriginOf(edit),
            lyricRevision = latest.lyricSyncRevision
        )
    }

    companion object {
        fun isIn(sync: SyncSong): Boolean = !sync.customName.isNullOrBlank() || !sync.customArtist.isNullOrBlank() ||
            !sync.customCoverUrl.isNullOrBlank() || sync.userLyricOffsetMs != 0L || sync.lyricSyncRevision > 0L

        /** 其他设备上改过的歌；没改过返回 null */
        fun from(sync: SyncSong, song: Song): StoredEdit? {
            if (!isIn(sync)) return null
            val isLyricEdited = sync.lyricSyncEdited == true
            val edit = SongEdit(
                title = sync.customName?.takeIf { it.isNotBlank() },
                artist = sync.customArtist?.takeIf { it.isNotBlank() },
                coverUrl = song.coverUrl?.takeIf { !sync.customCoverUrl.isNullOrBlank() },
                lyric = sync.matchedLyric?.takeIf { isLyricEdited },
                translation = sync.matchedTranslatedLyric?.takeIf { isLyricEdited },
                romanization = sync.matchedRomanizedLyric?.takeIf { isLyricEdited },
                lyricOffsetMs = sync.userLyricOffsetMs,
                lyricSource = sync.matchedLyricSource?.takeIf { isLyricEdited },
                lyricSongId = sync.matchedSongId?.takeIf { isLyricEdited }
            )
            val original = SongMapping.toSong(sync.copy(customName = null, customArtist = null, customCoverUrl = null))
            return StoredEdit(edit, original.title, original.artist, original.coverUrl, sync.lyricSyncRevision)
        }
    }
}

/** 用户能改的三样信息 */
enum class SongLabel { TITLE, ARTIST, COVER }

internal class SongEditStore(private val context: LibraryContext) {
    /** 改过歌名、歌手或封面的歌。平台列表里点播放时要换成改过的样子，所以常驻内存，歌词不在里面 */
    private val renamed = MutableStateFlow<Map<String, StoredEdit>>(emptyMap())

    /** 每记一次改动加一 */
    private val changes = MutableStateFlow(0)

    /** 曲库在哪一版时算的 [lyricsDigest] */
    @Volatile
    private var digested: Pair<Long, Int>? = null

    /** 改过歌词的一千首就有好几兆，所以只挑出歌名、歌手和封面，也不让别的读取等着。读的时候用户又改了歌，读到的就可能是旧的，要再读一次 */
    suspend fun loadRenamed() {
        while (true) {
            val before = changes.value
            val known = renamed.value
            val stored = readRenamed()
            if (changes.value != before || !renamed.compareAndSet(known, stored)) continue
            // 同步写完时已经通知过一次，那时名字还没换，开着的页面要再读一遍
            if (stored != known) context.notifyChanged()
            return
        }
    }

    /** 改过的和改之前的都要，认播客的一期时看的是原来的歌手 */
    private suspend fun readRenamed(): Map<String, StoredEdit> = context.database.readAside {
        query(
            "SELECT song_key, json_extract(payload, '$.edit.title'), json_extract(payload, '$.edit.artist'), json_extract(payload, '$.edit.coverUrl'), " +
                "json_extract(payload, '$.title'), json_extract(payload, '$.artist'), json_extract(payload, '$.coverUrl') " +
                "FROM song_edits WHERE json_valid(payload)"
        ) { row ->
            val edit = SongEdit(row.textOrNull(1), row.textOrNull(2), row.textOrNull(3))
            val title = row.textOrNull(4)
            val artist = row.textOrNull(5)
            if (!edit.hasInfo || title == null || artist == null) null else row.getText(0) to StoredEdit(edit, title, artist, row.textOrNull(6))
        }
    }.value.filterNotNull().toMap()

    private fun SQLiteStatement.textOrNull(index: Int): String? = if (isNull(index)) null else getText(index)

    /** 平台给的歌换成改过的样子 */
    fun decorate(songs: List<Song>): List<Song> = if (renamed.value.isEmpty()) songs else songs.map(::decorate)

    fun decorate(song: Song): Song = renamed.value[song.key]?.applyToFresh(song) ?: song

    /** 是不是网易云播客的一期。用户或模组改过名字的，按原来的样子认 */
    fun isEpisode(shown: Song): Boolean {
        val song = ShownLabels.original(shown)
        return song.isEpisode || renamed.value[song.key]?.let { song.copy(artist = it.artist).isEpisode } == true
    }

    /** 是不是同一个单 P 视频。认的是原来的歌名，用户改过名字的也认得出 */
    fun isSameVideo(one: Song, other: Song): Boolean = unedited(one).isSameVideo(unedited(other))

    /** 用户和模组改之前的歌名、歌手 */
    fun unedited(shown: Song): Song =
        ShownLabels.original(shown).let { song -> renamed.value[song.key]?.let { song.copy(title = it.title, artist = it.artist) } ?: song }

    suspend fun edit(key: String): SongEdit? = context.database.use { storedEdit(key) }?.takeUnless { it.isUntouched }?.edit

    /**
     * 哪些歌改过歌词、改成了什么，合成一个数。歌词没动时不变。
     * 只看版本号不够：从别的设备同步来的歌词，版本号可以和本机的一样。全部歌词可能有好几兆，所以曲库没动过就用上次算好的
     */
    suspend fun lyricsDigest(): Int {
        val revision = context.revision.value
        digested?.takeIf { it.first == revision }?.let { return it.second }
        val digest = context.database.readAside {
            query(
                "SELECT song_key, json_extract(payload, '$.lyricRevision'), json_extract(payload, '$.edit.lyric', '$.edit.translation', '$.edit.romanization', " +
                    "'$.edit.lyricSource', '$.edit.lyricSongId', '$.lyricRevision') FROM song_edits WHERE json_valid(payload) ORDER BY song_key"
            ) { row -> if (row.isNull(1) || row.getLong(1) <= 0L) null else 31 * row.getText(0).hashCode() + row.getText(2).hashCode() }
        }.value.filterNotNull().hashCode()
        digested = revision to digest
        return digest
    }

    /** 歌词改到第几版了，没改过是 0 */
    suspend fun lyricRevision(key: String): Long = context.database.use { storedEdit(key) }?.lyricRevision ?: 0L

    /** 改之前的歌名、歌手和封面；没改过就是它自己 */
    suspend fun original(song: Song): Song = context.database.use { storedEdit(song.key) }?.takeUnless { it.isUntouched }
        ?.let { song.copy(title = it.title, artist = it.artist, coverUrl = it.coverUrl) } ?: ShownLabels.original(song)

    /** 这些歌里改过的，连同改之前的样子 */
    suspend fun stored(keys: Collection<String>): Map<String, StoredEdit> = context.database.use {
        val edited = editedKeys()
        keys.filter { it in edited }.mapNotNull { key -> storedEdit(key)?.let { key to it } }.toMap()
    }

    /** 返回改过之后的歌。[isQuiet] 时界面不跟着刷新，用在一次改很多首的时候 */
    suspend fun save(shown: Song, wanted: SongEdit, isQuiet: Boolean = false): Song {
        val song = ShownLabels.original(shown)
        val edit = ShownLabels.untouched(shown, wanted)
        val stored = context.editQuietly { write(song, edit, storedEdit(song.key)).also { touchPlaylists(listOf(song)) } }
        remember(mapOf(song.key to stored))
        if (!isQuiet) context.notifyChanged()
        return ShownLabels.edited(shown, stored.applyTo(song))
    }

    /** 只改歌名、歌手和封面。歌词和 [kept] 里的照写的那一刻存着的来，编辑页开着的时候可能刚从别的设备同步来新的 */
    suspend fun saveInfo(shown: Song, title: String?, artist: String?, coverUrl: String?, kept: Set<SongLabel> = emptySet()): Song = saveAll(listOf(shown)) { _, before ->
        val stored = before?.edit ?: SongEdit()
        val typed = ShownLabels.untouched(shown, SongEdit(title, artist, coverUrl))
        stored.copy(
            title = if (SongLabel.TITLE in kept) stored.title else typed.title, artist = if (SongLabel.ARTIST in kept) stored.artist else typed.artist,
            coverUrl = if (SongLabel.COVER in kept) stored.coverUrl else typed.coverUrl
        )
    }.single()

    /** 一批歌一起写，全部写完界面才刷新一次，[isQuiet] 时不刷新。[change] 拿到的是写的那一刻存着的改动，没改过时为空 */
    suspend fun saveAll(songs: List<Song>, isQuiet: Boolean = false, change: (Song, StoredEdit?) -> SongEdit): List<Song> {
        val saved = LinkedHashMap<String, StoredEdit>()
        val updated = context.editQuietly {
            songs.map { shown ->
                val song = ShownLabels.original(shown)
                val before = storedEdit(song.key)
                val stored = write(song, change(song, before), before)
                saved[song.key] = stored
                ShownLabels.edited(shown, stored.applyTo(song))
            }.also { touchPlaylists(songs) }
        }
        // 界面一刷新就会来问改过的歌名，要先记好
        remember(saved)
        if (!isQuiet) context.notifyChanged()
        return updated
    }

    private fun Database.Session.write(song: Song, edit: SongEdit, before: StoredEdit?): StoredEdit {
        val changesLyrics = !(before?.edit ?: SongEdit()).sameLyrics(edit)
        // 恢复原样以后，平台或文件里的信息可能又更新过，以现在的为准
        val plain = before?.takeUnless { it.isUntouched }
        val stored = StoredEdit(
            edit = edit,
            title = plain?.title ?: song.title, artist = plain?.artist ?: song.artist,
            coverUrl = if (plain == null) song.coverUrl else plain.coverUrl,
            lyricRevision = if (changesLyrics) nextLyricSyncRevision(before?.lyricRevision ?: 0L, context.now()) else before?.lyricRevision ?: 0L,
            cleared = EditedPart.entries.filterTo(HashSet()) { part -> !part.isIn(edit) && before != null && (part in before.cleared || part.isIn(before.edit)) }
        )
        putEdit(song.key, stored)
        saveSongUpdates(listOf(stored.applyTo(song)))
        writeEditToRows(song.key, stored)
        return stored
    }

    private fun Database.Session.touchPlaylists(songs: List<Song>) {
        val time = context.now()
        executeEach("UPDATE playlists SET $NEXT_VERSION WHERE id IN (SELECT playlist_id FROM playlist_items WHERE song_key = ?)", songs) { arrayOf(time, it.key) }
    }

    /** 只动了歌词的不用管，动了也只换这几首：整张歌单一起补时，每首都重读全部歌词太慢 */
    private fun remember(edits: Map<String, StoredEdit>) {
        changes.update { it + 1 }
        renamed.update { known ->
            known - edits.keys + edits.filterValues { it.edit.hasInfo }.mapValues { (_, stored) -> stored.withoutLyrics() }
        }
    }

    private fun StoredEdit.withoutLyrics() = copy(edit = SongEdit(edit.title, edit.artist, edit.coverUrl), lyricRevision = 0, cleared = emptySet())
}

private fun decodeEdit(text: String): StoredEdit? =
    runCatching { LenientJson.decodeFromString(StoredEdit.serializer(), text) }.getOrNull()

internal fun Database.Session.storedEdit(key: String): StoredEdit? =
    queryOne("SELECT payload FROM song_edits WHERE song_key = ?", key) { it.getText(0) }?.let(::decodeEdit)?.let { stored ->
        if (stored.isUntouched) stored.freshened(queryOne("SELECT payload FROM songs WHERE song_key = ?", key) { it.getText(0) }) else stored
    }

/** 已经恢复原样的，曲库里现在的样子就是原来的样子，比恢复那时记下的新 */
private fun StoredEdit.freshened(row: String?): StoredEdit =
    row?.let(::decodeSong)?.let { copy(title = it.title, artist = it.artist, coverUrl = it.coverUrl) } ?: this

internal fun Database.Session.storedEdits(): MutableMap<String, StoredEdit> =
    query("SELECT e.song_key, e.payload, s.payload FROM song_edits e LEFT JOIN songs s ON s.song_key = e.song_key") { row ->
        decodeEdit(row.getText(1))?.let { row.getText(0) to if (it.isUntouched && !row.isNull(2)) it.freshened(row.getText(2)) else it }
    }.filterNotNull().toMap(HashMap())

/** 改过的歌通常只有几十首，先拿名单，绝大多数歌就不用逐首去查 */
internal fun Database.Session.editedKeys(): Set<String> = query("SELECT song_key FROM song_edits") { it.getText(0) }.toHashSet()

internal fun Database.Session.putEdit(key: String, stored: StoredEdit) {
    if (stored.isBlank) return execute("DELETE FROM song_edits WHERE song_key = ?", key)
    execute("INSERT OR REPLACE INTO song_edits(song_key, payload) VALUES (?, ?)", key, LenientJson.encodeToString(StoredEdit.serializer(), stored))
}

/** 同步直接读歌单和历史里的记录，改动要写进去。本地文件不参与同步，没有记录可写 */
internal fun Database.Session.writeEditToRows(key: String, stored: StoredEdit) {
    val song = queryOne("SELECT payload FROM songs WHERE song_key = ?", key) { it.getText(0) }?.let(::decodeSong) ?: return
    val fresh = SongMapping.toSync(song)
    fun edited(payload: ByteArray?): ByteArray? =
        (payload?.let { SyncSong.serializer().unpack(it) } ?: fresh)?.let { SyncSong.serializer().pack(stored.applyTo(it)) }
    val items = query("SELECT playlist_id, sync FROM playlist_items WHERE song_key = ?", key) { it.getLong(0) to it.blobOrNull(1) }
    for ((playlist, payload) in items) {
        execute("UPDATE playlist_items SET sync = ? WHERE playlist_id = ? AND song_key = ?", edited(payload), playlist, key)
    }
    val history = query("SELECT sync FROM history WHERE song_key = ?", key) { listOf(it.blobOrNull(0)) }.firstOrNull() ?: return
    execute("UPDATE history SET sync = ? WHERE song_key = ?", edited(history.single()), key)
}

/**
 * 把其他设备上的改动收下来。
 *
 * 歌单里的记录是合并好的结果，直接以它为准；历史和歌词表里的可能是旧的，[onlyMissing] 时只补本机没有的。
 * 歌词有版本号，分得出谁新，所以本机改过也会换成新的那份。
 *
 * [edits] 是本机现有的全部改动，写了什么它也跟着变，连着调用几次时传同一份。返回曲库里跟着改写过的歌
 */
internal fun Database.Session.adoptEdits(
    songs: List<Pair<SyncSong, Song>>, onlyMissing: Boolean, edits: MutableMap<String, StoredEdit> = storedEdits()
): Set<String> {
    val rewritten = HashSet<String>()
    fun put(key: String, edit: StoredEdit) {
        putEdit(key, edit)
        if (edit.isBlank) edits.remove(key) else edits[key] = edit
    }
    for ((sync, song) in songs) {
        val incoming = StoredEdit.from(sync, song)
        val key = song.key
        val current = edits[key]
        if (incoming == null && current == null) continue
        if (current != null && onlyMissing) {
            val latest = current.withLatestLyrics(sync, song)
            if (latest != current) put(key, latest)
            continue
        }
        // 本机自选的封面同步不出去，合并结果里没有，留着
        val kept = current?.edit?.coverUrl?.takeIf { incoming?.edit?.coverUrl == null && !it.startsWith("http") }
        if (incoming == null) {
            // 本机改动还没轮到同步时，写回会因为版本号对不上而放弃，走到这里说明别的设备已经恢复了原样
            val restored = current?.copy(edit = SongEdit(coverUrl = kept), lyricRevision = 0, cleared = emptySet()) ?: continue
            if (restored == current) continue
            put(key, restored)
            rewriteSong(key, restored)
            rewritten += key
            continue
        }
        val merged = incoming.copy(edit = incoming.edit.withOriginOf(current?.edit).let { if (kept == null) it else it.copy(coverUrl = kept) })
        if (merged == current) continue
        put(key, merged)
        rewriteSong(key, merged)
        rewritten += key
    }
    return rewritten
}

internal fun Database.Session.rewriteSong(key: String, stored: StoredEdit) {
    val song = queryOne("SELECT payload FROM songs WHERE song_key = ?", key) { it.getText(0) }?.let(::decodeSong) ?: return
    writeSongRow(stored.applyTo(song))
}

/** 把一首歌上的改动转给另一首。那首自己改过的不动，返回有没有转 */
internal fun Database.Session.passEdit(from: String, to: String): Boolean {
    val edit = storedEdit(from)?.takeIf { storedEdit(to)?.isUntouched != false } ?: return false
    val song = queryOne("SELECT payload FROM songs WHERE song_key = ?", to) { it.getText(0) }?.let(::decodeSong) ?: return false
    val passed = edit.copy(title = song.title, artist = song.artist, coverUrl = song.coverUrl)
    putEdit(to, passed)
    rewriteSong(to, passed)
    return true
}
