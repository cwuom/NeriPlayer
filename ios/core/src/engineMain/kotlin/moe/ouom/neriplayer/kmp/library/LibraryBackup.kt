package moe.ouom.neriplayer.kmp.library

import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.engine.SyncSystemPlaylists
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.playlist.normalizedForDisplayOrder
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackCursor
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.Database.Companion.LOCAL_FILES_ID
import moe.ouom.neriplayer.kmp.model.Song

/** 恢复之后告诉用户的几个数 */
data class RestoreReport(val createdPlaylists: Int, val mergedPlaylists: Int, val addedSongs: Int)

/**
 * 歌单、历史、统计和不喜欢名单的备份文件，和安卓“备份歌单”导出的是同一种，两边可以互相导入。
 *
 * 恢复只添不减：已有的歌单补上缺的歌，没有的新建，播放次数取大的那份
 */
internal class LibraryBackup(private val context: LibraryContext, private val sync: LibrarySync, private val hasSynced: () -> Boolean) {
    private val database = context.database

    /** 安卓不认识的字段会跳过，所以多写了一项收藏的歌单和专辑 */
    @Serializable
    private class Content(
        val version: String = "",
        val playlists: List<SyncPlaylist> = emptyList(),
        val favoritePlaylists: List<SyncFavoritePlaylist> = emptyList(),
        val recentPlays: List<SyncRecentPlay> = emptyList(),
        val legacyLyricCandidates: List<SyncSong> = emptyList(),
        val lyricOverrides: List<SyncSong> = emptyList(),
        val dislikeEntries: List<SyncDislikeEntry> = emptyList(),
        val dislikeDeletions: List<SyncDislikeDeletion> = emptyList(),
        val playbackStats: List<SyncTrackStat> = emptyList(),
        val playbackStatBuckets: List<SyncPlaybackStatBucket> = emptyList(),
        val playbackStatsClearedAt: Long = 0L
    )

    suspend fun write(path: String) {
        val now = context.now()
        sync.snapshot().use { dataset ->
            val data = dataset.data
            File(path).outputStream().use { file ->
                val out = Writer(file)
                out.raw("{\"version\":\"$VERSION\",\"timestamp\":$now")
                out.list("playlists", SyncPlaylist.serializer(), data.playlists.filterNot { it.isDeleted })
                out.list("favoritePlaylists", SyncFavoritePlaylist.serializer(), data.favoritePlaylists.filterNot { it.isDeleted })
                out.list("recentPlays", SyncRecentPlay.serializer(), data.recentPlays)
                out.list("legacyLyricCandidates", SyncSong.serializer(), emptyList())
                out.list("lyricOverrides", SyncSong.serializer(), data.lyricOverrides)
                out.list("dislikeEntries", SyncDislikeEntry.serializer(), data.dislikeEntries)
                out.list("dislikeDeletions", SyncDislikeDeletion.serializer(), data.dislikeDeletions)
                out.pages("playbackStats", SyncTrackStat.serializer(), dataset.playback.openTracks())
                out.pages("playbackStatBuckets", SyncPlaybackStatBucket.serializer(), dataset.playback.openBuckets())
                out.raw(",\"playbackStatsClearedAt\":${data.playbackStatsClearedAt},\"exportDate\":\"${Instant.fromEpochMilliseconds(now)}\"}")
                out.flush()
            }
        }
    }

    /** 不是备份文件时返回 null */
    suspend fun restore(path: String): RestoreReport? {
        val file = File(path)
        if (file.length() > MAX_BYTES) throw IOException("backup is too large")
        val content = try {
            Format.decodeFromString(Content.serializer(), file.readBytes().decodeToString().removePrefix("\uFEFF"))
        } catch (_: SerializationException) {
            return null
        }
        if (content.version !in SUPPORTED) return null
        val report = context.edit {
            val before = playlistStates()
            val edits = storedEdits()
            val adopted = HashSet<Long>()
            val report = addPlaylists(content.playlists.filterNot { it.isDeleted || it.id == LOCAL_FILES_ID }, edits, adopted)
            recordChange(before, playlistStates(), context.now(), PlaylistAction.IMPORT, adopted = adopted)
            addSavedCollections(content.favoritePlaylists.filterNot { it.isDeleted })
            addHistory(content.recentPlays)
            adoptEdits((content.lyricOverrides + content.legacyLyricCandidates).map { it to SongMapping.toSong(it) }, onlyMissing = true, edits)
            // 备份里取消过的，不能把现在还不喜欢的也取消掉。这里没有的要把取消记下来，不然云端旧的那条又会回来
            saveDislikeBook(dislikeBook().adding(content.dislikeEntries, content.dislikeDeletions, context.now()))
            report
        }
        sync.restoreStatistics(content.playbackStats, content.playbackStatBuckets, content.playbackStatsClearedAt)
        return report
    }

    /** 备份之后取消收藏的也加回来。删除记录比备份新，修改时间要算现在，否则下次同步又会被删掉 */
    private fun Database.Session.addSavedCollections(collections: List<SyncFavoritePlaylist>) {
        val known = query("SELECT source, id, is_deleted FROM saved_collections") { (it.getText(0) to it.getLong(1)) to (it.getLong(2) != 0L) }.toMap()
        val now = context.now()
        val added = collections.mapNotNull { item ->
            when (known[item.source to item.id]) {
                null -> item
                true -> item.copy(modifiedAt = maxOf(item.modifiedAt, now))
                false -> null
            }
        }
        putSavedCollections(added)
        noteRestored(added.map(::restoredCollection), now)
    }

    private fun Database.Session.addPlaylists(playlists: List<SyncPlaylist>, edits: MutableMap<String, StoredEdit>, adopted: MutableSet<Long>): RestoreReport {
        var created = 0
        var merged = 0
        var songs = 0
        // 后面几张还没建的也算用掉了，不然会被当成同一张，歌加到别人那里去
        val reserved = playlists.mapTo(HashSet()) { it.id }
        // 按名字只认恢复之前就有的，这次建的可能因为重名改过名，正好和备份里的另一张一样。编号对得上的也留给编号，一张只认一次
        val named = query("SELECT name, id FROM playlists WHERE is_favorites = 0 ORDER BY id DESC") { it.getText(0) to it.getLong(1) }
            .filter { it.second !in reserved }.toMap(HashMap())
        val names = playlists.mapTo(HashSet()) { it.name.trim() }
        val restored = HashSet<String>()
        for (playlist in playlists) {
            val target = existing(playlist, named)
            // 空的当成新建的一张：接着用原来的编号，同步时会被当成在这里清空了
            val knownId = if (playlist.songs.isEmpty()) 0L else playlist.id
            val id = target ?: insertPlaylist(freePlaylistName(playlist.name, others = names), context.now(), knownId, reserved).also {
                created++
                if (it == knownId) adopted += it
            }
            // 每台设备都有“我喜欢的音乐”，还没和云端对过时，里面的几首是刚装好时点的
            val isAsBackedUp = id in adopted || isUntouched(id) || (id == FAVORITES_ID && !hasSynced())
            val before = version(id)
            val ownEdits = if (id == FAVORITES_ID && isAsBackedUp) playlistKeys(id).filter(edits::containsKey) else emptyList()
            val added = addSongs(id, playlist.normalizedForDisplayOrder().songs, edits)
            // 恢复不算在这里改过，修改时间还是备份里的。算成刚改的话，第一次同步就会用旧的顺序和歌曲信息盖掉云端更新的
            if (isAsBackedUp && added > 0) {
                setVersion(id, playlist.modifiedAt)
                // 连本机自己改过的歌名也会跟着输给云端
                if (before > playlist.modifiedAt) noteOwnEdits(ownEdits, before)
            }
            if (added > 0) restored += restoredPlaylist(id)
            if (target != null && added > 0) merged++
            songs += added
        }
        noteRestored(restored, context.now())
        return RestoreReport(created, merged, songs)
    }

    /** 先按编号认，再按名字认 */
    private fun Database.Session.existing(playlist: SyncPlaylist, named: MutableMap<String, Long>): Long? {
        if (SyncSystemPlaylists.isFavorites(playlist.id, playlist.name)) return FAVORITES_ID
        return queryOne("SELECT id FROM playlists WHERE id = ?", playlist.id) { it.getLong(0) } ?: named.remove(playlist.name)
    }

    private fun Database.Session.addSongs(id: Long, songs: List<SyncSong>, edits: MutableMap<String, StoredEdit>): Int {
        val records = songs.map { SongMapping.toSong(it) to it }.distinctBy { it.first.key }
        addMissingSongs(records.map { it.first })
        // 新加进来的才算，已经在歌单里的歌保持原来的位置
        val payloads = records.associate { (song, sync) -> song.key to SyncSong.serializer().pack(sync) }
        val added = insertOnTop(id, records.map { it.first }, context.now(), payloads)
        adoptEdits(records.map { (song, sync) -> sync to song }, onlyMissing = true, edits)
        return added
    }

    private fun Database.Session.addHistory(plays: List<SyncRecentPlay>) {
        val records = plays.map { it to SongMapping.toSong(it.song) }.sortedByDescending { it.first.playedAt }.distinctBy { it.second.key }
        val known = query("SELECT song_key, last_played_at FROM history") { it.getText(0) to it.getLong(1) }.toMap()
        val added = records.filter { (play, song) -> play.playedAt > (known[song.key] ?: Long.MIN_VALUE) }
        val moved = outliveDeletions(records, added, known)
        addMissingSongs(records.map { it.second })
        executeEach(
            "INSERT INTO history(song_key, last_played_at, resume_ms, sync) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT(song_key) DO UPDATE SET last_played_at = excluded.last_played_at, resume_ms = excluded.resume_ms",
            added
        ) { (play, song) -> arrayOf(song.key, play.playedAt, play.resumePositionMs, SyncSong.serializer().pack(play.song)) }
        executeEach("UPDATE history SET last_played_at = ? WHERE song_key = ?", moved) { (key, time) -> arrayOf(time, key) }
        noteRestored(added.flatMap { (play) -> play.song.deletionKeys().map(::restoredPlay) }, context.now())
    }

    /**
     * 备份之后从历史里删掉的歌，播放时间要挪到删除之后，不然下次同步又会被删掉。
     * 删除记录可能已经传到别的设备，只清掉本机的不够。
     *
     * 备份里的歌先后顺序不能变，排在它后面的也跟着往后让。备份里没有的歌一律不动：
     * 时间改晚了，别的设备上还没传过来的删除就不作数了。返回要挪的歌和新的时间
     */
    private fun Database.Session.outliveDeletions(
        records: List<Pair<SyncRecentPlay, Song>>, added: List<Pair<SyncRecentPlay, Song>>, known: Map<String, Long>
    ): List<Pair<String, Long>> {
        val deletedAt = syncRows(SyncRowKind.PLAY_DELETION, SyncRecentPlayDeletion.serializer()).associate { it.stableKey() to it.deletedAt }
        if (deletedAt.isEmpty()) return emptyList()
        val overruled = ArrayList<String>()
        val deletions = HashMap<String, Long>()
        for ((play, song) in added) {
            val keys = play.song.deletionKeys()
            val time = keys.mapNotNull(deletedAt::get).maxOrNull() ?: continue
            if (time < play.playedAt) continue
            deletions[song.key] = time
            overruled += keys
        }
        removeSyncRows(SyncRowKind.PLAY_DELETION, overruled)
        return movedPast(deletions, records.associate { (play, song) -> song.key to maxOf(play.playedAt, known[song.key] ?: Long.MIN_VALUE) })
    }

    /** 一条一条写，统计有几万行也不会在内存里拼成一整份 */
    private class Writer(private val file: OutputStream) {
        private val pending = StringBuilder()

        fun raw(text: String) {
            pending.append(text)
            if (pending.length > BUFFER) flush()
        }

        fun <T> list(name: String, format: KSerializer<T>, items: List<T>) {
            raw(",\"$name\":[")
            items.forEachIndexed { index, item -> raw((if (index == 0) "" else ",") + Format.encodeToString(format, item)) }
            raw("]")
        }

        suspend fun <T> pages(name: String, format: KSerializer<T>, cursor: SyncPlaybackCursor<T>) {
            raw(",\"$name\":[")
            var first = true
            try {
                while (true) {
                    val page = cursor.nextPage().ifEmpty { break }
                    for (item in page) {
                        raw((if (first) "" else ",") + Format.encodeToString(format, item))
                        first = false
                    }
                }
            } finally {
                cursor.close()
            }
            raw("]")
        }

        fun flush() {
            file.write(pending.toString().encodeToByteArray())
            pending.clear()
        }
    }

    private companion object {
        const val VERSION = "2.3"
        val SUPPORTED = setOf("2.0", "2.1", "2.2", VERSION)
        const val MAX_BYTES = 64L * 1024 * 1024
        const val BUFFER = 1 shl 18

        /** 安卓用 Gson 写，字段名就是属性名，没有值的写成 null 或者不写 */
        @OptIn(ExperimentalSerializationApi::class)
        val Format = Json {
            encodeDefaults = true
            explicitNulls = false
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
