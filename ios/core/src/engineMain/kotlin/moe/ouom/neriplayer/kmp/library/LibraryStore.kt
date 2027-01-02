package moe.ouom.neriplayer.kmp.library

import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.sync.SyncLocalPlaylistPlaybackStat
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.sync.identity.identity
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.Database.Companion.LOCAL_FILES_ID
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson

data class LocalPlaylist(
    val id: Long,
    val name: String,
    val songCount: Int,
    /** 前几首歌里不重复的封面，最多四张 */
    val covers: List<String>,
    /** 从这张歌单里播放并计入统计的次数 */
    val playCount: Long = 0
) {
    val coverUrl: String? get() = covers.firstOrNull()
    val isFavorites: Boolean get() = id == FAVORITES_ID
    /** 扫描到的本地文件，内容跟着文件走，不能手动增删 */
    val isLocalFiles: Boolean get() = id == LOCAL_FILES_ID
    val isSystem: Boolean get() = isFavorites || isLocalFiles
}

data class DownloadRecord(
    val song: Song,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String?,
    val quality: String?
)

/** 一首下载好的歌和下完的时刻 */
internal data class FinishedDownload(val record: DownloadRecord, val finishedAt: Long)

/** 刚从“本地文件”里移走的歌 */
class HiddenSongs internal constructor(internal val rows: List<Row>) {
    val count: Int get() = rows.size

    internal class Row(
        val key: String, val path: String, val size: Long, val modifiedAt: Long, val addedAt: Long, val albumArtist: String, val year: Long
    )
}

/** 登记过的一个本地文件。[stamp] 是最近一次扫描看到的“大小:修改时间”，位置上换了别的文件就对不上 */
data class KnownFile(val path: String, val stamp: String) {
    /** 扫描时大小没变就还当作那个文件，这里用同一条规则 */
    internal fun hasSize(bytes: Long): Boolean = stamp.substringBefore(':') == bytes.toString()
}

/** 扫描到的一个本地文件 */
data class LocalFile(
    val song: Song, val relativePath: String, val sizeBytes: Long, val modifiedAt: Long,
    /** 专辑归类要用，没写时为空和 0 */
    val albumArtist: String = "", val year: Int = 0
)

/** 要存成歌单的一组歌 */
internal class NamedSongs(val name: String, val songs: List<Song>)

data class PlayedSong(val song: Song, val playCount: Int, val lastPlayedAt: Long)

private fun Database.Session.registeredPath(key: String): String? =
    queryOne("SELECT relative_path FROM local_songs WHERE song_key = ?", key) { it.getText(0) }

/** 只有扫描能更新路径。只从列表隐藏的歌没有登记行，路径还留在歌曲信息里 */
internal fun Database.Session.saveSongUpdates(songs: List<Song>) {
    if (songs.none { it.platform == Platform.LOCAL }) return saveSongs(songs)
    saveSongs(songs.map { song ->
        if (song.platform != Platform.LOCAL) return@map song
        val path = registeredPath(song.key)
            ?: queryOne("SELECT payload FROM songs WHERE song_key = ?", song.key) { it.getText(0) }?.let(::decodeSong)?.relativePath
        if (path == null || path == song.relativePath) song else song.copy(relativePath = path)
    })
}

/** 放歌时顺带更新库里存的资料。平台换过歌名、歌手或封面的返回 true，列着它的页面也要跟着换 */
internal fun Database.Session.renewSong(song: Song): Boolean {
    fun stored() = queryOne("SELECT payload FROM songs WHERE song_key = ?", song.key) { it.getText(0) }
    val before = stored()
    saveSongUpdates(listOf(song))
    return before != null && before != stored()
}

internal class LibraryStore(private val context: LibraryContext) {
    private val database get() = context.database
    private fun now() = context.now()

    /** 收藏、听过或者下载过的 */
    suspend fun isKnown(key: String): Boolean = database.use { queryOne("SELECT 1 FROM songs WHERE song_key = ?", key) { true } ?: false }

    /**
     * 同一首歌有新旧两种编号，[earlier] 是不是比 [over] 更该用。先看哪个在歌单里，不然红心会不见、还会再加一首一样的；
     * 再看哪个下载好了。两样都没有时，听过旧的就用旧的。备份和同步随时会带来旧编号的播放记录，不能因此换掉正在用的那个
     */
    suspend fun prefers(earlier: String, over: String): Boolean = isKnown(earlier) && database.use {
        fun has(table: String, key: String) = queryOne("SELECT 1 FROM $table WHERE song_key = ? LIMIT 1", key) { true } ?: false
        val held = listOf("playlist_items", "downloads").firstOrNull { has(it, earlier) || has(it, over) }
        held == null || has(held, earlier)
    }

    // region 歌单

    /** 我喜欢的音乐在最前，本地文件在最后，中间是自己建的 */
    suspend fun playlists(): List<LocalPlaylist> = database.use {
        val covers = query(
            """SELECT ranked.playlist_id, s.payload FROM (
                SELECT playlist_id, song_key, ROW_NUMBER() OVER (PARTITION BY playlist_id ORDER BY position) AS place
                FROM playlist_items
            ) ranked JOIN songs s ON s.song_key = ranked.song_key WHERE ranked.place <= $COVER_CANDIDATES
            ORDER BY ranked.playlist_id, ranked.place"""
        ) { row -> row.getLong(0) to decodeSong(row.getText(1))?.coverUrl }.groupBy({ it.first }, { it.second })
        val plays = syncRows(SyncRowKind.PLAYLIST_PLAY, SyncLocalPlaylistPlaybackStat.serializer()).associate { it.playlistId to it.totalPlayCount }
        val saved = query(
            """SELECT p.id, p.name, (SELECT COUNT(*) FROM playlist_items i WHERE i.playlist_id = p.id)
            FROM playlists p ORDER BY p.is_favorites DESC, p.position, p.id"""
        ) { row ->
            LocalPlaylist(
                id = row.getLong(0),
                name = row.getText(1),
                songCount = row.getLong(2).toInt(),
                covers = covers[row.getLong(0)].orEmpty().filterNotNull().distinct().take(4),
                playCount = plays[row.getLong(0)] ?: 0L
            )
        }
        val fileCovers = query("$LOCAL_SONGS LIMIT $COVER_CANDIDATES", map = ::readSong).mapNotNull { it?.coverUrl }.distinct().take(4)
        val fileCount = queryOne("SELECT COUNT(*) FROM local_songs") { it.getLong(0).toInt() } ?: 0
        saved + LocalPlaylist(LOCAL_FILES_ID, "本地文件", fileCount, fileCovers, plays[LOCAL_FILES_ID] ?: 0L)
    }

    /** 曲库每次变化加一 */
    val revision: StateFlow<Long> get() = context.revision

    /** 歌单有哪些、叫什么、里面是哪些歌。播放和下载也会让 [revision] 变，靠它看出歌单本身变没变 */
    suspend fun playlistsDigest(): Int = database.use {
        val names = query("SELECT id, name FROM playlists ORDER BY is_favorites DESC, position, id") { it.getLong(0) to it.getText(1) }
        val items = query("SELECT playlist_id, song_key FROM playlist_items ORDER BY playlist_id, position") { 31 * it.getLong(0).toInt() + it.getText(1).hashCode() }
        31 * names.hashCode() + items.hashCode()
    }

    suspend fun createPlaylist(name: String): Long = context.edit { created(checkedPlaylistName(name, exceptId = 0)) }

    /** 把一批歌存成新歌单，返回最后用的名字：太长会截短，重名会加上序号 */
    suspend fun savePlaylist(name: String, songs: List<Song>): String = savePlaylists(listOf(NamedSongs(name, songs))).single()

    /** 一次存几张，要么都在要么都不在 */
    internal suspend fun savePlaylists(lists: List<NamedSongs>): List<String> = context.edit {
        lists.map { list -> freePlaylistName(list.name).also { title -> created(title, list.songs) } }
    }

    /** 导入外部歌单：同名的接着往里加，已有的歌跳过，返回歌单编号和真正加进去的数量 */
    suspend fun importInto(name: String, songs: List<Song>): Pair<Long, Int> = context.edit {
        val title = name.trim()
        val existing = query("SELECT id, name FROM playlists WHERE is_favorites = 0") { it.getLong(0) to it.getText(1) }
            .firstOrNull { it.second.trim().equals(title, ignoreCase = true) }?.first
        if (existing != null) return@edit existing to recording(listOf(existing), now(), PlaylistAction.IMPORT) { insertOnTop(existing, songs, now()) }
        created(checkedPlaylistName(title, exceptId = 0), songs, PlaylistAction.IMPORT) to songs.distinctBy { it.key }.size
    }

    private fun Database.Session.created(title: String, songs: List<Song> = emptyList(), action: PlaylistAction = PlaylistAction.CREATE): Long {
        val id = insertPlaylist(title, now())
        if (songs.isNotEmpty()) insertOnTop(id, songs, now())
        recordChange(emptyList(), playlistStates(listOf(id)), now(), action)
        return id
    }

    suspend fun renamePlaylist(id: Long, name: String) = context.edit { rename(id, checkedPlaylistName(name, exceptId = id)) }

    /** 太长会截短，重名会加上序号，返回最后用的名字 */
    suspend fun renamePlaylistFreely(id: Long, name: String): String = context.edit { freePlaylistName(name, exceptId = id).also { rename(id, it) } }

    private fun Database.Session.rename(id: Long, title: String) = recording(listOf(id), now()) {
        execute("UPDATE playlists SET name = ?, $NEXT_VERSION WHERE id = ? AND is_favorites = 0", title, now(), id)
    }

    suspend fun deletePlaylists(ids: List<Long>) = context.edit {
        val own = ids.filterNot { it.isSystemPlaylist }
        recording(own, now()) { deletePlaylistRows(own, now()) }
    }

    suspend fun reorderPlaylists(ids: List<Long>) = context.edit {
        val current = query("SELECT id FROM playlists WHERE is_favorites = 0 ORDER BY position, id") { it.getLong(0) }
        val ordered = (ids.filter(current::contains) + current).distinct()
        if (ordered == current) return@edit
        val time = context.now()
        // 歌单之间的顺序属于全局状态，全部刷新修改时间，同步才看得出顺序变了
        executeEach("UPDATE playlists SET position = ?, $NEXT_VERSION WHERE id = ?", ordered.withIndex().toList()) { (index, id) ->
            arrayOf(index + 1L, time, id)
        }
    }

    /** 歌单自己保存的顺序，不看显示时用的排序方式 */
    suspend fun playlistSongs(id: Long): List<Song> = if (id == LOCAL_FILES_ID) localSongs() else database.use {
        query(
            "SELECT s.payload FROM playlist_items i JOIN songs s ON s.song_key = i.song_key " +
                "WHERE i.playlist_id = ? ORDER BY i.position",
            id, map = ::readSong
        ).filterNotNull()
    }

    /** 每张歌单里有哪些歌名、译名、歌手和专辑，一行一个，搜歌单时用。一个曲库几千首，只取这几样比整首读出来快得多 */
    suspend fun playlistTexts(): Map<Long, String> = database.use {
        query(
            "SELECT i.playlist_id, json_extract(s.payload, '$.title'), json_extract(s.payload, '$.subtitle'), json_extract(s.payload, '$.artist'), " +
                "json_extract(s.payload, '$.album') FROM (SELECT playlist_id, song_key FROM playlist_items " +
                "UNION ALL SELECT $LOCAL_FILES_ID, song_key FROM local_songs) i JOIN songs s ON s.song_key = i.song_key WHERE json_valid(s.payload)"
        ) { row -> row.getLong(0) to (1..4).filterNot(row::isNull).joinToString("\n", transform = row::getText) }
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.joinToString("\n") }

    /** 每张歌单里有哪些歌，顺序和 [playlistSongs] 一样。同一首歌只解一次；整个曲库都要读，另开连接，不让界面排在后面 */
    suspend fun songsByPlaylist(): Map<Long, List<Song>> = database.readAside {
        val songs = query(
            "SELECT song_key, payload FROM songs WHERE song_key IN (SELECT song_key FROM playlist_items UNION SELECT song_key FROM local_songs)"
        ) { row -> row.getText(0) to decodeSong(row.getText(1)) }.toMap()
        val files = query("SELECT l.song_key FROM local_songs l JOIN songs s ON s.song_key = l.song_key ORDER BY l.added_at DESC, s.title") { it.getText(0) }
        val items = query("SELECT playlist_id, song_key FROM playlist_items ORDER BY playlist_id, position") { it.getLong(0) to it.getText(1) }
        (items.groupBy({ it.first }, { it.second }) + (LOCAL_FILES_ID to files)).mapValues { (_, keys) -> keys.mapNotNull(songs::get) }
    }.value

    /** 每首歌的加入时间和播放统计 */
    suspend fun songFacts(id: Long): Map<String, SongFacts> = database.use {
        val source = if (id == LOCAL_FILES_ID) "SELECT song_key, added_at AS joined_at FROM local_songs" else
            "SELECT song_key, joined_at FROM playlist_items WHERE playlist_id = $id"
        query(
            "SELECT i.song_key, i.joined_at, COALESCE(SUM(t.play_count), 0), COALESCE(SUM(t.heard_ms), 0), COALESCE(MAX(t.last_played_at), 0) " +
                "FROM ($source) i LEFT JOIN track_stats t ON t.song_key = i.song_key GROUP BY i.song_key"
        ) { it.getText(0) to SongFacts(it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4)) }.toMap()
    }

    fun notifyChanged() = context.notifyChanged()

    /** [fromSync] 表示不是用户点的，是和别处对齐时改的 */
    suspend fun addToPlaylist(id: Long, songs: List<Song>, fromSync: Boolean = false): Int =
        context.edit { recording(listOf(id), now(), fromSync = fromSync) { insertOnTop(id, songs, now()) } }

    suspend fun removeFromPlaylist(id: Long, keys: List<String>, fromSync: Boolean = false) =
        context.edit { recording(listOf(id), now(), fromSync = fromSync) { removeItems(id, keys, now()) } }

    suspend fun reorderPlaylist(id: Long, keys: List<String>, action: PlaylistAction? = null) = context.edit {
        recording(listOf(id), now(), action) { writeOrder(id, keys, now()) }
    }

    // endregion

    // region 喜欢

    /** 第一次打开，曲库刚建好 */
    suspend fun isNew(): Boolean = database.use { queryOne("SELECT 1 FROM playlists WHERE id = ?", FAVORITES_ID) { true } != true }

    suspend fun ensureFavorites() = database.transaction { insertFavorites() }

    private fun Database.Session.insertFavorites() {
        // 修改时间写 0：刚装好的空歌单不该盖过其他设备上的
        execute(
            "INSERT OR IGNORE INTO playlists(id, name, position, created_at, updated_at, is_favorites) VALUES (?, ?, 0, ?, 0, 1)",
            FAVORITES_ID, "我喜欢的音乐", now()
        )
    }

    suspend fun favoriteKeys(): Set<String> = database.use {
        query("SELECT song_key FROM playlist_items WHERE playlist_id = ?", FAVORITES_ID) { it.getText(0) }.toSet()
    }

    /** 收藏里的视频。单 P 的有新旧两种编号，收藏的是一种、从别处点进来的是另一种也要认得出 */
    suspend fun favoriteVideos(): List<Song> = database.use { favoriteVideos() }

    private fun Database.Session.favoriteVideos(): List<Song> = query(
        "SELECT s.payload FROM playlist_items i JOIN songs s ON s.song_key = i.song_key WHERE i.playlist_id = ? AND s.platform = ?",
        FAVORITES_ID, Platform.BILIBILI.name, map = ::readSong
    ).filterNotNull()

    /** 收藏里的网易云歌曲编号，值是它是不是播客单集 */
    suspend fun neteaseFavorites(): Map<Long, Boolean> = database.use {
        // 查不到内容的也要算在内，漏掉的会被当成已经取消收藏
        val rows = query(
            "SELECT i.song_key, s.payload FROM playlist_items i LEFT JOIN songs s ON s.song_key = i.song_key WHERE i.playlist_id = ?", FAVORITES_ID
        ) { row -> row.getText(0) to if (row.isNull(1)) null else row.getText(1) }.filter { it.first.startsWith("netease:") }
        val episodes = episodes(rows.mapNotNull { it.second?.let(::decodeSong) })
        rows.mapNotNull { (key, _) -> key.substringAfter(':').toLongOrNull()?.let { it to (key in episodes) } }.toMap()
    }

    /** 这些歌里哪些是网易云播客的单集。用户或模组改过名字的，按原来的样子认 */
    suspend fun episodesIn(songs: List<Song>): Set<String> = database.use { episodes(songs) }

    private fun Database.Session.episodes(songs: List<Song>): Set<String> {
        val edited = editedKeys()
        return songs.map(ShownLabels::original).filter { song ->
            song.isEpisode || song.key in edited && storedEdit(song.key)?.let { song.copy(artist = it.artist).isEpisode } == true
        }.mapTo(HashSet()) { it.key }
    }

    suspend fun setFavorite(song: Song, favorite: Boolean) = context.edit {
        insertFavorites()
        val twins = if (song.platform == Platform.BILIBILI) favoriteVideos().filter { isSameVideo(it, song) }.map { it.key } else emptyList()
        // 已经用另一种编号收藏过了
        if (favorite && twins.isNotEmpty()) return@edit
        recording(listOf(FAVORITES_ID), now()) {
            if (favorite) insertOnTop(FAVORITES_ID, listOf(song), now()) else removeItems(FAVORITES_ID, listOf(song.key) + twins, now())
        }
    }

    /** 还没收藏的才加，先后不变。返回加了几首和这一次的操作记录，撤销时只收回这一次加的 */
    suspend fun addFavorites(songs: List<Song>): Pair<Int, Long> = context.edit {
        insertFavorites()
        val videos = if (songs.any { it.platform == Platform.BILIBILI }) favoriteVideos().toMutableList() else mutableListOf()
        // 已经用另一种编号收藏过的、这一批里前面有过的，不算没收藏
        val missing = songs.filter { song ->
            val isNew = videos.none { isSameVideo(it, song) }
            if (isNew && song.platform == Platform.BILIBILI) videos += song
            isNew
        }
        val added = recording(listOf(FAVORITES_ID), now()) { insertOnTop(FAVORITES_ID, missing, now()) }
        added to if (added == 0) 0L else queryOne("SELECT MAX(id) FROM playlist_changes") { it.getLong(0) } ?: 0L
    }

    // endregion

    // region 播放历史

    /** [playedAt] 是什么时候放的，为 null 时是刚刚放的，一定排在最前面 */
    suspend fun recordPlay(song: Song, playedAt: Long? = null) {
        val isRenewed = context.log {
            val isRenewed = renewSong(song)
            val keys = SongMapping.toSync(song)?.deletionKeys().orEmpty()
            // 只清掉本机的删除记录不够，云端那条可能已经传上去了，所以时间要排到它后面
            val deletedAt = keys.mapNotNull { syncRow(SyncRowKind.PLAY_DELETION, it, SyncRecentPlayDeletion.serializer())?.deletedAt }.maxOrNull()
            val time = maxOf(playedAt ?: timeForNewPlay(), deletedAt?.nextMoment() ?: Long.MIN_VALUE)
            execute(
                "INSERT INTO history(song_key, last_played_at) VALUES (?, ?) " +
                    "ON CONFLICT(song_key) DO UPDATE SET last_played_at = MAX(last_played_at, excluded.last_played_at), resume_ms = 0",
                song.key, time
            )
            keepEdits(listOf(song))
            removeSyncRows(SyncRowKind.PLAY_DELETION, keys)
            isRenewed
        }
        if (isRenewed) context.notifyChanged()
    }

    /** 恢复来的歌要排在删除之后，删除记录又可能来自时钟偏快的设备，所以历史里会有比现在还晚的时间 */
    private fun Database.Session.timeForNewPlay(): Long {
        val now = now()
        val newest = queryOne("SELECT last_played_at FROM history ORDER BY last_played_at DESC LIMIT 1") { it.getLong(0) } ?: return now
        return if (newest >= now) newest.nextMoment() else now
    }

    /** 长音频听到哪了，只记已经在历史里的；不通知界面，列表没有变化 */
    suspend fun rememberPosition(song: Song, positionMs: Long) {
        database.transaction {
            execute(
                // 时间一定要往后走，和同步过的那条一样的话，合并会留下位置更大的，往回拖的进度就丢了
                "UPDATE history SET resume_ms = ?, last_played_at = ? WHERE song_key = ? AND resume_ms != ?",
                positionMs, timeForNewPlay(), song.key, positionMs
            )
        }
        context.noteChange()
    }

    suspend fun rememberedPosition(song: Song): Long = database.use {
        queryOne("SELECT resume_ms FROM history WHERE song_key = ?", song.key) { it.getLong(0) } ?: 0L
    }

    suspend fun recentlyPlayed(limit: Int): List<PlayedSong> = history("h.last_played_at DESC", limit)

    suspend fun mostPlayed(limit: Int): List<PlayedSong> = history("COALESCE(t.play_count, 0) DESC, h.last_played_at DESC", limit)

    private suspend fun history(order: String, limit: Int): List<PlayedSong> = database.use {
        query(
            "SELECT s.payload, COALESCE(t.play_count, 0), h.last_played_at FROM history h JOIN songs s ON s.song_key = h.song_key " +
                "LEFT JOIN (SELECT song_key, SUM(play_count) AS play_count FROM track_stats GROUP BY song_key) t ON t.song_key = h.song_key " +
                "ORDER BY $order LIMIT ?",
            limit
        ) { row -> readSong(row)?.let { PlayedSong(it, row.getLong(1).toInt(), row.getLong(2)) } }.filterNotNull()
    }

    suspend fun clearHistory() = context.edit { removeHistory(query("SELECT song_key FROM history") { it.getText(0) }) }

    suspend fun removeFromHistory(keys: List<String>) = context.edit { removeHistory(keys) }

    private fun Database.Session.removeHistory(keys: List<String>) {
        val time = now()
        val device = syncDeviceId()
        val deletions = keys.mapNotNull { key ->
            queryOne("SELECT s.payload, h.sync, h.last_played_at FROM history h JOIN songs s ON s.song_key = h.song_key WHERE h.song_key = ?", key) { row ->
                // 删除不能早于放的时间，不然同步会当成删除之后又听过，把它留下来
                PlayRecord(row.syncIdentity(1), maxOf(time, row.getLong(2)))
            }?.run { identity?.let { SyncRecentPlayDeletion(it.id, it.album, it.mediaUri, deletedAt, device) } }
        }
        putSyncRows(SyncRowKind.PLAY_DELETION, SyncRecentPlayDeletion.serializer(), deletions, SyncRecentPlayDeletion::stableKey)
        executeEach("DELETE FROM history WHERE song_key = ?", keys) { arrayOf(it) }
    }

    private class PlayRecord(val identity: SongIdentity?, val deletedAt: Long)

    // endregion

    /** 喜欢、歌单、本地和下载里的歌，每首只出现一次，连同加进来的时间，新的在前 */
    suspend fun librarySongs(): List<ShelvedSong> = database.use {
        query(
            "SELECT s.payload, a.added, l.album_artist, l.year FROM (SELECT song_key, MAX(added_at) AS added FROM (" +
                "SELECT song_key, added_at FROM playlist_items UNION ALL SELECT song_key, added_at FROM local_songs " +
                "UNION ALL SELECT song_key, completed_at FROM downloads) GROUP BY song_key) a " +
                "JOIN songs s ON s.song_key = a.song_key LEFT JOIN local_songs l ON l.song_key = a.song_key ORDER BY a.added DESC"
        ) { row ->
            readSong(row)?.let { ShelvedSong(it, row.getLong(1), if (row.isNull(2)) "" else row.getText(2), if (row.isNull(3)) 0 else row.getLong(3).toInt()) }
        }.filterNotNull()
    }

    // region 本地歌曲

    suspend fun localSongs(): List<Song> = database.use {
        query(LOCAL_SONGS, map = ::readSong).filterNotNull()
    }

    suspend fun localPath(key: String): String? = database.use { registeredPath(key) }

    suspend fun localFiles(keys: List<String>): Map<String, KnownFile> = database.use {
        keys.chunked(MAX_ARGUMENTS).flatMap { part ->
            query(
                "SELECT song_key, relative_path, size_bytes, modified_at FROM local_songs WHERE song_key IN (${part.joinToString(",") { "?" }})",
                *part.toTypedArray()
            ) { it.getText(0) to KnownFile(it.getText(1), "${it.getLong(2)}:${it.getLong(3)}") }
        }.toMap()
    }

    /** 相对路径对应的修改时间和大小，扫描时跳过没变的文件 */
    suspend fun localFileStamps(): Map<String, String> = database.use { stamps(null) + hiddenFiles() }

    private fun Database.Session.stamps(keys: List<String>?): Map<String, String> {
        val filter = keys?.let { "WHERE song_key IN (${it.joinToString(",") { "?" }})" }.orEmpty()
        return query("SELECT relative_path, size_bytes, modified_at FROM local_songs $filter", *keys.orEmpty().toTypedArray()) {
            it.getText(0) to "${it.getLong(1)}:${it.getLong(2)}"
        }.toMap()
    }

    /** 从列表里移走、但文件还留着的。扫描时当作没变过的文件，不会又冒出来 */
    private fun Database.Session.hiddenFiles(): Map<String, String> =
        value(KEY_HIDDEN)?.let { runCatching { LenientJson.decodeFromString(HIDDEN_FILES, it) }.getOrNull() }.orEmpty()

    /** 移走的歌还能从别的歌单播放。按标识找最新的位置，旧队列里记的路径可能已经是另一首歌 */
    suspend fun hiddenFile(key: String): KnownFile? = database.use {
        val path = queryOne("SELECT payload FROM songs WHERE song_key = ?", key) { it.getText(0) }?.let(::decodeSong)?.relativePath
        hiddenFiles()[path]?.let { KnownFile(path.orEmpty(), it) }
    }

    suspend fun hiddenFileCount(): Int = database.use { hiddenFiles().size }

    /** 只从“本地文件”里移走，文件和其他歌单不受影响。返回的内容用来撤销 */
    suspend fun hideLocalSongs(keys: List<String>): HiddenSongs {
        val rows = mutableListOf<HiddenSongs.Row>()
        context.change {
            keys.chunked(MAX_ARGUMENTS).forEach { part ->
                rows += query(
                    "SELECT song_key, relative_path, size_bytes, modified_at, added_at, album_artist, year FROM local_songs " +
                        "WHERE song_key IN (${part.joinToString(",") { "?" }})", *part.toTypedArray()
                ) { HiddenSongs.Row(it.getText(0), it.getText(1), it.getLong(2), it.getLong(3), it.getLong(4), it.getText(5), it.getLong(6)) }
                setValue(KEY_HIDDEN, LenientJson.encodeToString(HIDDEN_FILES, hiddenFiles() + stamps(part)))
                executeEach("DELETE FROM local_songs WHERE song_key = ?", part) { arrayOf(it) }
            }
        }
        return HiddenSongs(rows)
    }

    /** 撤销刚才的移除，加进来的时间也不变。期间文件被删掉的，下次扫描会再清理 */
    suspend fun unhideLocalSongs(hidden: HiddenSongs) = context.change {
        val paths = hidden.rows.mapTo(HashSet()) { it.path }
        setValue(KEY_HIDDEN, LenientJson.encodeToString(HIDDEN_FILES, hiddenFiles().filterKeys { it !in paths }))
        executeEach(
            "INSERT OR IGNORE INTO local_songs(song_key, relative_path, size_bytes, modified_at, added_at, album_artist, year) VALUES (?, ?, ?, ?, ?, ?, ?)", hidden.rows
        ) { arrayOf(it.key, it.path, it.size, it.modifiedAt, it.addedAt, it.albumArtist, it.year) }
    }

    /** 还是原来那首歌，歌单和历史都接得上。修改时间写成 0，之后重新扫描一次就会把标签读回来，文件不在了的也会清掉 */
    suspend fun restoreHiddenFiles() = context.change {
        val time = now()
        executeEach("INSERT OR IGNORE INTO local_songs(song_key, relative_path, size_bytes, modified_at, added_at) VALUES (?, ?, ?, 0, ?)", hiddenRows(hiddenFiles())) {
            arrayOf(it.key, it.path, it.size, time)
        }
        setValue(KEY_HIDDEN, null)
    }

    /**
     * 移走时只记了路径，标识到歌曲信息里找。已经没有地方用到的歌找不到，也不用管。
     * 一个位置上先后有过几首歌时，移走的是后来的那首
     */
    private fun Database.Session.hiddenRows(files: Map<String, String>): List<LocalRow> {
        return unlisted(files.keys).associateBy { it.relativePath.orEmpty() }
            .map { (path, song) -> LocalRow(song.key, path, files.getValue(path).substringBefore(':').toLongOrNull() ?: 0, now(), isHidden = true) }
    }

    /** 记着这些位置、但不在“本地文件”里的歌，后来的在后面 */
    private fun Database.Session.unlisted(paths: Set<String>): List<Song> = if (paths.isEmpty()) emptyList() else
        query("SELECT payload FROM songs WHERE platform = ? AND song_key NOT IN (SELECT song_key FROM local_songs) ORDER BY rowid", Platform.LOCAL.name) { it.getText(0) }
            .mapNotNull(::decodeSong).filter { it.relativePath in paths }

    /** 没登记的歌，歌曲信息里记的位置。那里已经是别的歌，或者它自己在等着读出来时没有 */
    suspend fun leftoverPath(song: Song): String? = song.relativePath?.takeIf { path ->
        database.use {
            song.key !in lostFiles() && queryOne("SELECT 1 FROM local_songs WHERE relative_path = ?", path) { true } == null &&
                hiddenRows(hiddenFiles().filterKeys { it == path }).all { it.key == song.key }
        }
    }

    /** [unreadSizes] 是这次没读出来的文件的大小。等着的歌里有对不上的，说明它等的那个已经读出来或者不在了 */
    suspend fun hasSettledFiles(unreadSizes: Set<Long>): Boolean =
        UNKNOWN_SIZE !in unreadSizes && database.use { lostFiles().values.any { it !in unreadSizes } }

    /** 位置给了别的歌、自己可能挪到了一个还读不出来的文件里的歌，和它的大小。旧版本不认识这一项，不影响它读别的 */
    private fun Database.Session.lostFiles(): Map<String, Long> =
        value(KEY_LOST)?.let { runCatching { LenientJson.decodeFromString(LOST_FILES, it) }.getOrNull() }.orEmpty().filterKeys { registeredPath(it) == null }

    /**
     * [existingPaths] 之外的记录说明文件已经被删掉，挪了位置或者改了名的除外。从列表里移走的歌也一样，它们可能还在歌单里。
     * [unreadSizes] 是这次没读出来的文件各有多大，连大小都不知道的算 [UNKNOWN_SIZE]。
     * 返回有没有把改过的歌名、歌词转到另一首歌上
     */
    suspend fun syncLocalFiles(changed: List<LocalFile>, existingPaths: Set<String>, unreadSizes: Set<Long> = emptySet()): Boolean =
        context.change {
            val arrived = withoutHidden(changed)
            val hidden = hiddenFiles()
            val taken = arrived.mapTo(HashSet()) { it.relativePath }
            val rows = query("SELECT song_key, relative_path, size_bytes, added_at FROM local_songs") {
                LocalRow(it.getText(0), it.getText(1), it.getLong(2), it.getLong(3))
            } + hiddenRows(hidden.filterKeys { it !in existingPaths || it in taken }) +
                lostFiles().map { (key, size) -> LocalRow(key, NO_PATH, size, now(), isHidden = true) }
            val files = if (arrived.isEmpty() || rows.isEmpty()) arrived else keepIdentity(rows, arrived, existingPaths, unreadSizes)
            val kept = files.mapTo(HashSet()) { it.song.key }
            val arrivedAt = files.mapTo(HashSet()) { it.relativePath }
            // 不在原来的位置了，或者一首歌挪到了另一首的位置上。可能是挪了位置、新的那份还没读出来，
            // 这时清掉的话，歌单和历史就再也接不上了，等读出来再说
            val (mayHaveMoved, stale) = rows.filter { it.key !in kept && (it.path !in existingPaths || it.path in arrivedAt) }
                .partition { it.size in unreadSizes || UNKNOWN_SIZE in unreadSizes }
            val waiting = mayHaveMoved.mapTo(HashSet()) { it.path }
            val stillHidden = hidden.filterKeys { if (it in existingPaths) it !in arrivedAt else it in waiting }
            if (stillHidden.size < hidden.size) setValue(KEY_HIDDEN, LenientJson.encodeToString(HIDDEN_FILES, stillHidden))
            val lost = mayHaveMoved.filter { it.path == NO_PATH || it.path in arrivedAt }
            setValue(KEY_LOST, if (lost.isEmpty()) null else LenientJson.encodeToString(LOST_FILES, lost.associate { it.key to it.size }))
            // 路径不能重复，两个文件对调名字时要先把旧的都拿掉
            executeEach("DELETE FROM local_songs WHERE song_key = ?", (stale + lost).map { it.key } + kept) { arrayOf(it) }
            saveSongs(files.map { it.song })
            val addedAt = rows.associate { it.key to it.addedAt }
            val time = now()
            executeEach("INSERT INTO local_songs(song_key, relative_path, size_bytes, modified_at, added_at, album_artist, year) VALUES (?, ?, ?, ?, ?, ?, ?)", files) {
                arrayOf(it.song.key, it.relativePath, it.sizeBytes, it.modifiedAt, addedAt[it.song.key] ?: time, it.albumArtist, it.year)
            }
            // 位置已经是新来的那首的了，以前在这里的再照着它放、照着它找，都会变成别的歌
            unlisted(arrivedAt).forEach { writeSongRow(it.copy(relativePath = null)) }
            val movesEdits = handOver(stale)
            executeEach("DELETE FROM playlist_items WHERE song_key = ?", stale) { arrayOf(it.key) }
            executeEach("DELETE FROM history WHERE song_key = ?", stale) { arrayOf(it.key) }
            movesEdits
        }

    /** 扫描途中被移走的，扫完不能又放回来。大小没变就还是那个文件，顺便记下新的修改时间，下次不用再读 */
    private fun Database.Session.withoutHidden(changed: List<LocalFile>): List<LocalFile> {
        val hidden = hiddenFiles()
        if (hidden.isEmpty()) return changed
        val (still, visible) = changed.partition { hidden[it.relativePath]?.substringBefore(':') == it.sizeBytes.toString() }
        if (still.isNotEmpty()) {
            setValue(KEY_HIDDEN, LenientJson.encodeToString(HIDDEN_FILES, hidden + still.associate { it.relativePath to "${it.sizeBytes}:${it.modifiedAt}" }))
        }
        return visible
    }

    private class LocalRow(val key: String, val path: String, val size: Long, val addedAt: Long, val isHidden: Boolean = false)

    /**
     * 标识是按第一次见到的路径算的。文件挪了位置或者改了名还是同一首歌，
     * 继续用原来的标识，歌单、喜欢和历史才不会丢。大小和时长都一样就当作同一个文件
     */
    private fun Database.Session.keepIdentity(rows: List<LocalRow>, changed: List<LocalFile>, existingPaths: Set<String>, unreadSizes: Set<Long>): List<LocalFile> {
        val arrived = changed.associateBy { it.relativePath }
        val displaced = rows.filter { row -> row.path !in existingPaths || arrived[row.path]?.let { it.sizeBytes != row.size } == true }
            .groupBy { it.size to storedDuration(it.key) }
            .mapValues { ArrayDeque(it.value) }
        val byPath = rows.associateBy { it.path }
        val matched = changed.associateWith { file ->
            val same = displaced[file.sizeBytes to file.song.durationMs] ?: return@associateWith null
            // 本来就在这里、大小和时长也没变的还是它自己。换成另一份的标识，它自己的收藏和历史就没了
            byPath[file.relativePath]?.takeIf { it.size == file.sizeBytes && storedDuration(it.key) == file.song.durationMs }?.key ?: same.removeFirstOrNull()?.key
        }
        val used = matched.values.filterNotNullTo(HashSet())
        // 内容换了但位置没变，多半是改过标签。连时长都变了的，移走的歌看不见它换没换，
        // 别处又有一个还读不出来、和原来一样大的，就是原来那首挪走了、来了另一首，不能冒用它在歌单里的位置
        val settled = changed.associateWith { file ->
            matched[file] ?: byPath[file.relativePath]?.takeIf { row ->
                !row.isHidden && row.size !in unreadSizes || storedDuration(row.key) == file.song.durationMs
            }?.key?.takeIf { used.add(it) }
        }
        used += rows.map { it.key }
        return changed.map { file ->
            val key = settled[file]
            val id = when {
                key != null -> key.removePrefix(LOCAL_PREFIX)
                used.add(file.song.key) -> return@map file
                // 这个位置以前那首已经挪走，标识还在用
                else -> generateSequence(2) { it + 1 }.map { "${file.song.id}-$it" }.first { used.add(LOCAL_PREFIX + it) }
            }
            file.copy(song = file.song.copy(id = id))
        }
    }

    private fun Database.Session.storedDuration(key: String): Long? =
        queryOne("SELECT payload FROM songs WHERE song_key = ?", key) { it.getText(0) }?.let(::decodeSong)?.durationMs

    /**
     * 文件没了，曲库里还有一模一样的另一份时，用户存在它上面的都转给那一份。多半是删掉了多余的，
     * 也可能是挪过来盖住了另一份，都还是同一首歌。返回有没有转过改动
     */
    private fun Database.Session.handOver(gone: List<LocalRow>): Boolean {
        if (gone.isEmpty()) return false
        val sizes = gone.mapTo(HashSet()) { it.size }
        val left = query("SELECT song_key, size_bytes FROM local_songs ORDER BY added_at DESC") { it.getText(0) to it.getLong(1) }
            .filter { (_, size) -> size in sizes }.mapNotNull { (key, size) -> content(key, size) }
        return gone.count { row ->
            val heir = content(row.key, row.size)?.let { lost -> left.lastOrNull(lost::isCopyOf) }
            heir != null && passOn(row.key, heir.key)
        } > 0
    }

    private class Content(val key: String, val size: Long, val durationMs: Long, val title: String, val artist: String) {
        /**
         * 看着是不是同一个文件。歌曲和它的伴奏大小、时长可能一样，还要歌名也对得上。
         * 没有标签的用文件名当歌名，复制出来的后面会多个序号。两边都有序号、又不一样的是分段的录音，不是谁复制了谁
         */
        fun isCopyOf(other: Content): Boolean = size == other.size && durationMs == other.durationMs && artist == other.artist &&
            (title == other.title || title.replace(COPY_NUMBER, "") == other.title || other.title.replace(COPY_NUMBER, "") == title)
    }

    private fun Database.Session.content(key: String, size: Long): Content? {
        val song = queryOne("SELECT payload FROM songs WHERE song_key = ?", key) { it.getText(0) }?.let(::decodeSong) ?: return null
        val edited = storedEdit(key)
        return Content(key, size, song.durationMs, edited?.title ?: song.title, edited?.artist ?: song.artist)
    }

    private fun Database.Session.passOn(gone: String, heir: String): Boolean {
        for (table in listOf("playlist_items", "track_stats", "day_stats")) execute("UPDATE OR IGNORE $table SET song_key = ? WHERE song_key = ?", heir, gone)
        // 两份都放过时，留最近一次放的和它的进度
        execute(
            "INSERT INTO history(song_key, last_played_at, resume_ms, sync) SELECT ?, last_played_at, resume_ms, sync FROM history WHERE song_key = ? " +
                "ON CONFLICT(song_key) DO UPDATE SET last_played_at = excluded.last_played_at, resume_ms = excluded.resume_ms, sync = excluded.sync " +
                "WHERE excluded.last_played_at > history.last_played_at", heir, gone
        )
        return passEdit(gone, heir)
    }

    // endregion

    // region 下载

    suspend fun downloads(): List<DownloadRecord> = finishedDownloads().map { it.record }

    /** 最近下好的在前 */
    suspend fun finishedDownloads(): List<FinishedDownload> = database.use {
        query(
            "SELECT s.payload, d.file_name, d.size_bytes, d.mime_type, d.quality, d.completed_at FROM downloads d " +
                "JOIN songs s ON s.song_key = d.song_key ORDER BY d.completed_at DESC"
        ) { row -> readDownload(row)?.let { FinishedDownload(it, row.getLong(5)) } }.filterNotNull()
    }

    suspend fun download(key: String): DownloadRecord? = database.use { downloadsWhere("d.song_key = ?", key) }.firstOrNull()

    /** 这首歌下载好的那份。单 P 视频有新旧两种编号，存的是一种、放的是另一种也要找得到 */
    suspend fun download(song: Song): DownloadRecord? = download(song.key) ?: if (song.platform != Platform.BILIBILI) null else
        database.use { downloadsWhere("d.song_key LIKE ?", "bili:${song.id}%").singleOrNull { isSameVideo(it.song, song) } }

    /** 认的是原来的歌名，改过名字的也认得出 */
    private fun Database.Session.isSameVideo(one: Song, other: Song): Boolean = one.id == other.id && plain(one).isSameVideo(plain(other))

    private fun Database.Session.plain(shown: Song): Song =
        ShownLabels.original(shown).let { song -> storedEdit(song.key)?.let { song.copy(title = it.title) } ?: song }

    suspend fun downloadsOf(songs: List<Song>): Map<String, DownloadRecord> {
        val records = downloads()
        val byKey = records.associateBy { it.song.key }
        val videos = records.filter { it.song.platform == Platform.BILIBILI }.groupBy { it.song.id }
        return songs.mapNotNull { song ->
            (byKey[song.key] ?: videos[song.id]?.let { same -> database.use { same.singleOrNull { isSameVideo(it.song, song) } } })?.let { song.key to it }
        }.toMap()
    }

    private fun Database.Session.downloadsWhere(condition: String, value: String): List<DownloadRecord> = query(
        "SELECT s.payload, d.file_name, d.size_bytes, d.mime_type, d.quality FROM downloads d JOIN songs s ON s.song_key = d.song_key WHERE $condition",
        value, map = ::readDownload
    ).filterNotNull()

    suspend fun saveDownload(record: DownloadRecord) {
        context.change {
            saveSongUpdates(listOf(record.song))
            execute(
                "INSERT OR REPLACE INTO downloads(song_key, file_name, size_bytes, mime_type, quality, completed_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?)",
                record.song.key, record.fileName, record.sizeBytes, record.mimeType, record.quality, now()
            )
        }
    }

    suspend fun setDownloadSize(song: Song, bytes: Long) {
        // 记录里可能是同一个视频的另一种编号
        val key = download(song)?.song?.key ?: return
        context.change { execute("UPDATE downloads SET size_bytes = ? WHERE song_key = ?", bytes, key) }
    }

    suspend fun removeDownload(key: String) {
        context.change { execute("DELETE FROM downloads WHERE song_key = ?", key) }
    }

    private fun readDownload(row: SQLiteStatement): DownloadRecord? = readSong(row)?.let {
        DownloadRecord(
            song = it,
            fileName = row.getText(1),
            sizeBytes = row.getLong(2),
            mimeType = if (row.isNull(3)) null else row.getText(3),
            quality = if (row.isNull(4)) null else row.getText(4)
        )
    }

    // endregion

    // region 搜索记录与键值

    suspend fun searchHistory(): List<String> = database.use {
        query("SELECT query FROM search_history ORDER BY searched_at DESC LIMIT ?", MAX_SEARCHES) { it.getText(0) }
    }

    suspend fun rememberSearch(query: String) {
        val text = query.trim().ifEmpty { return }
        database.transaction {
            execute("INSERT OR REPLACE INTO search_history(query, searched_at) VALUES (?, ?)", text, now())
            execute(
                "DELETE FROM search_history WHERE query IN (SELECT query FROM search_history ORDER BY searched_at DESC LIMIT -1 OFFSET ?)",
                MAX_SEARCHES
            )
        }
    }

    suspend fun forgetSearch(query: String) = database.use { execute("DELETE FROM search_history WHERE query = ?", query) }

    suspend fun clearSearchHistory() = database.use { execute("DELETE FROM search_history") }

    suspend fun value(name: String): String? = database.use { value(name) }

    suspend fun setValue(name: String, value: String?) = database.use { setValue(name, value) }

    suspend fun setValues(values: Map<String, String?>) = database.transaction { values.forEach { (name, value) -> setValue(name, value) } }

    // endregion

    /** 没有任何地方引用的歌曲信息只会越攒越多，启动后清一次 */
    suspend fun removeOrphans() {
        database.transaction {
            execute(
                "DELETE FROM songs WHERE song_key NOT IN (SELECT song_key FROM playlist_items) " +
                    "AND song_key NOT IN (SELECT song_key FROM history) " +
                    "AND song_key NOT IN (SELECT song_key FROM local_songs) " +
                    "AND song_key NOT IN (SELECT song_key FROM downloads) " +
                    "AND song_key NOT IN (SELECT song_key FROM track_stats) " +
                    "AND song_key NOT IN (SELECT song_key FROM day_stats)"
            )
        }
    }

    private companion object {
        const val COVER_CANDIDATES = 12
        const val MAX_SEARCHES = 20
        const val MAX_ARGUMENTS = 500
        const val KEY_HIDDEN = "hidden_files"
        const val LOCAL_PREFIX = "local:"
        const val UNKNOWN_SIZE = 0L
        val COPY_NUMBER = Regex("""([\s_-]+[(（]?|[(（])([1-9]\d?|副本|copy)[)）]?$""", RegexOption.IGNORE_CASE)
        val HIDDEN_FILES = MapSerializer(String.serializer(), String.serializer())
        const val KEY_LOST = "lost_files"
        const val NO_PATH = ""
        val LOST_FILES = MapSerializer(String.serializer(), Long.serializer())
        const val LOCAL_SONGS =
            "SELECT s.payload FROM local_songs l JOIN songs s ON s.song_key = l.song_key ORDER BY l.added_at DESC, s.title"
    }
}
