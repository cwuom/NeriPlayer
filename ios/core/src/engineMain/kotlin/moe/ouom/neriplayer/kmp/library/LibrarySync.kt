package moe.ouom.neriplayer.kmp.library

import moe.ouom.neriplayer.data.model.heartbeat.toSyncDislikeEntry
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.sync.CURRENT_SYNC_METADATA_VERSION
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncLocalPlaylistPlaybackBucket
import moe.ouom.neriplayer.data.model.sync.SyncLocalPlaylistPlaybackStat
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistUsageDeletion
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistUsageStat
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.engine.SyncSystemPlaylists
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.data.sync.merge.stats.SyncPlaybackStatsMergePolicy
import moe.ouom.neriplayer.data.sync.merge.stats.SyncPlaylistUsageStatsMergePolicy
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.sync.playlist.normalizedForDisplayOrder
import moe.ouom.neriplayer.data.sync.runtime.SyncLocalDataStore
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackCursor
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackSink
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.Database.Companion.LOCAL_FILES_ID
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 把曲库交给同步，再把合并结果写回来 */
internal class LibrarySync(
    private val context: LibraryContext,
    private val datasets: SyncPlaybackDatasetStore,
    private val deviceName: String
) : SyncLocalDataStore {
    private val database get() = context.database

    override suspend fun awaitInitialized(): Boolean = true

    override fun mutationVersion(): Long = context.mutationVersion

    // region 读出

    override suspend fun snapshot(): SyncDataset {
        val data = database.use { readData() }
        val sink = datasets.newOrderedSink()
        try {
            copyStatistics(sink)
            return SyncDataset(SyncSongLyricMergePolicy.prepareLegacy(data), sink.seal())
        } finally {
            sink.close()
        }
    }

    private fun Database.Session.readData(): SyncData {
        val carried = carriedSync()
        val dislikes = dislikeBook()
        return carried.copy(
            dislikeEntries = dislikes.entries.map { it.toSyncDislikeEntry() },
            dislikeDeletions = dislikes.deletions,
            deviceId = syncDeviceId(),
            deviceName = deviceName,
            lastModified = context.now(),
            playlists = readPlaylists() + readDeletedPlaylists(),
            favoritePlaylists = query("SELECT payload FROM saved_collections ORDER BY sort_order DESC, source, id") { SyncFavoritePlaylist.serializer().unpack(it.getBlob(0)) }.filterNotNull(),
            recentPlays = readHistory(),
            recentPlayDeletions = syncRows(SyncRowKind.PLAY_DELETION, SyncRecentPlayDeletion.serializer()),
            playbackStatsClearedAt = statsClearedAt(),
            playlistSongDeletions = syncRows(SyncRowKind.SONG_DELETION, SyncPlaylistSongDeletion.serializer()),
            playlistUsageStats = syncRows(SyncRowKind.USAGE, SyncPlaylistUsageStat.serializer()),
            playlistUsageDeletions = syncRows(SyncRowKind.USAGE_DELETION, SyncPlaylistUsageDeletion.serializer()),
            localPlaylistPlaybackStats = syncRows(SyncRowKind.PLAYLIST_PLAY, SyncLocalPlaylistPlaybackStat.serializer()),
            localPlaylistPlaybackBuckets = syncRows(SyncRowKind.PLAYLIST_PLAY_DAY, SyncLocalPlaylistPlaybackBucket.serializer())
        )
    }

    private fun Database.Session.readPlaylists(): List<SyncPlaylist> =
        query("SELECT id, name, created_at, updated_at FROM playlists ORDER BY is_favorites DESC, position, id") { row ->
            SyncPlaylist(
                id = row.getLong(0), name = row.getText(1), createdAt = row.getLong(2), modifiedAt = row.getLong(3),
                songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
            )
        }.map { playlist -> playlist.copy(songs = readItems(playlist.id).mapNotNull(Item::toSync)) }

    private fun Database.Session.readDeletedPlaylists(): List<SyncPlaylist> =
        query("SELECT playlist_id, deleted_at FROM playlist_deletions WHERE playlist_id NOT IN (SELECT id FROM playlists) ORDER BY playlist_id") { row ->
            SyncPlaylist(id = row.getLong(0), modifiedAt = row.getLong(1), isDeleted = true, songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION)
        }

    private fun Database.Session.readItems(playlistId: Long): List<Item> = query(
        "SELECT s.payload, i.added_at, i.tokens, i.sync FROM playlist_items i JOIN songs s ON s.song_key = i.song_key " +
            "WHERE i.playlist_id = ? ORDER BY i.position",
        playlistId
    ) { row -> readSong(row)?.let { Item(it, row.getLong(1), row.getText(2), row.blobOrNull(3)) } }.filterNotNull()

    private class Item(val song: Song, val addedAt: Long, val tokens: String, val payload: ByteArray?) {
        val key: String get() = song.key
        val isLocalOnly: Boolean get() = song.platform == Platform.LOCAL && payload == null

        fun toSync(): SyncSong? = (payload?.let { SyncSong.serializer().unpack(it) } ?: SongMapping.toSync(song))?.copy(
            addedAt = addedAt, syncMembershipTokens = tokens.toMembershipTokens(), syncMetadataVersion = CURRENT_SYNC_METADATA_VERSION
        )

        fun sameAs(other: Item): Boolean = key == other.key && addedAt == other.addedAt && tokens == other.tokens &&
            (payload === other.payload || (payload != null && other.payload != null && payload.contentEquals(other.payload)))
    }

    private fun Database.Session.readHistory(): List<SyncRecentPlay> {
        val device = syncDeviceId()
        return query(
            "SELECT s.payload, h.last_played_at, h.resume_ms, h.sync FROM history h JOIN songs s ON s.song_key = h.song_key ORDER BY h.last_played_at DESC, h.song_key"
        ) { row ->
            val song = row.blobOrNull(3)?.let { SyncSong.serializer().unpack(it) } ?: readSong(row)?.let(SongMapping::toSync)
            song?.let { SyncRecentPlay(it.id, it, row.getLong(1), device, row.getLong(2)) }
        }.filterNotNull()
    }

    /** 统计可能有几万行，一页一页搬，不会全部堆在内存里。本地文件的统计只留在本机 */
    private suspend fun copyStatistics(sink: SyncPlaybackSink) {
        var identity = ""
        while (true) {
            val page = database.use {
                withOwnMoods(query("SELECT song_key, payload FROM track_stats WHERE identity > ? AND identity NOT LIKE 'local:%' ORDER BY identity LIMIT $PAGE", identity) {
                    it.getText(0) to (SyncTrackStat.serializer().unpack(it.getBlob(1)) ?: error("unreadable statistics row"))
                })
            }
            if (page.isEmpty()) break
            sink.appendTracks(page)
            identity = page.last().identityKey
        }
        var day = Long.MIN_VALUE
        identity = ""
        while (true) {
            val page = database.use {
                query("SELECT payload FROM day_stats WHERE (day_start, identity) > (?, ?) AND identity NOT LIKE 'local:%' ORDER BY day_start, identity LIMIT $PAGE", day, identity) {
                    SyncPlaybackStatBucket.serializer().unpack(it.getBlob(0)) ?: error("unreadable statistics row")
                }
            }
            if (page.isEmpty()) break
            sink.appendBuckets(page)
            day = page.last().dayStartAt
            identity = page.last().identityKey
        }
    }

    // endregion

    // region 写回

    override suspend fun apply(dataset: SyncDataset, remoteChanged: Boolean, expectedMutationVersion: Long): Boolean =
        applyWithPlaylistCheckpoint(dataset, remoteChanged, expectedMutationVersion) {}

    override suspend fun applyWithPlaylistCheckpoint(
        dataset: SyncDataset,
        remoteChanged: Boolean,
        expectedMutationVersion: Long,
        onPlaylistsApplied: () -> Unit
    ): Boolean {
        val applied = database.transaction {
            // 合并期间用户又改了歌单，合并结果已经过时，留给下一次同步
            if (context.mutationVersion != expectedMutationVersion) return@transaction false
            writeData(dataset.data)
            true
        }
        if (!applied) return false
        onPlaylistsApplied()
        // 统计的合并只取较大值，写到一半中断也没关系，下次接着合并
        if (dataset.playbackOffersMoods || !dataset.playbackMatchesCaptured) {
            dataset.playback.openTracks().forEachPage { page -> database.transaction { mergeTracks(page) } }
        }
        if (!dataset.playbackMatchesCaptured) {
            dataset.playback.openBuckets().forEachPage { page -> database.transaction { mergeDays(page) } }
        }
        context.notifyChanged()
        return true
    }

    private suspend fun <T> SyncPlaybackCursor<T>.forEachPage(action: suspend (List<T>) -> Unit) {
        try {
            while (true) action(nextPage().ifEmpty { return })
        } finally {
            close()
        }
    }

    private fun Database.Session.writeData(data: SyncData) {
        val before = playlistStates()
        writePlaylists(data)
        recordChange(before, playlistStates(), context.now(), fromSync = true)
        execute("DELETE FROM saved_collections")
        putSavedCollections(data.favoritePlaylists)
        writeHistory(data)
        adoptEdits(data.lyricOverrides.map { it to SongMapping.toSong(it) }, onlyMissing = true)
        replaceSyncRows(SyncRowKind.SONG_DELETION, SyncPlaylistSongDeletion.serializer(), data.playlistSongDeletions, SyncPlaylistSongDeletion::rowKey)
        replaceSyncRows(SyncRowKind.PLAY_DELETION, SyncRecentPlayDeletion.serializer(), data.recentPlayDeletions, SyncRecentPlayDeletion::stableKey)
        writeUsage(data)
        saveDislikeBook(dislikeBook().merging(data.dislikeEntries, data.dislikeDeletions, context.now()))
        val carried = SyncData(lastModified = 0L, biliVideoSkipRules = data.biliVideoSkipRules, lyricOverrides = data.lyricOverrides)
        putCarriedSync(carried)
        applyStatsClear(data.playbackStatsClearedAt)
    }

    private fun Database.Session.writePlaylists(data: SyncData) {
        val (deleted, kept) = data.playlists.partition { it.isDeleted }
        kept.filter { it.id != LOCAL_FILES_ID }.forEachIndexed { index, playlist ->
            val id = if (SyncSystemPlaylists.isFavorites(playlist.id, playlist.name)) FAVORITES_ID else playlist.id
            execute(
                "INSERT INTO playlists(id, name, position, created_at, updated_at, is_favorites) VALUES (?, ?, ?, ?, ?, ?) " +
                    "ON CONFLICT(id) DO UPDATE SET name = excluded.name, position = excluded.position, updated_at = excluded.updated_at",
                id, playlist.name, index, playlist.createdAt, playlist.modifiedAt, id == FAVORITES_ID
            )
            writeItems(id, playlist.normalizedForDisplayOrder().songs)
        }
        adoptPlaylistEdits(kept.flatMap { it.songs })
        executeEach("DELETE FROM playlist_deletions WHERE playlist_id = ?", kept) { arrayOf(it.id) }
        executeEach("DELETE FROM playlists WHERE id = ? AND is_favorites = 0", deleted) { arrayOf(it.id) }
        executeEach("INSERT OR REPLACE INTO playlist_deletions(playlist_id, deleted_at) VALUES (?, ?)", deleted) { arrayOf(it.id, it.modifiedAt) }
    }

    /** 同一首歌在几张歌单里可能一份改过一份没改，取改过的那份 */
    private fun Database.Session.adoptPlaylistEdits(songs: List<SyncSong>) {
        if (editedKeys().isEmpty() && songs.none(StoredEdit::isIn)) return
        val best = songs.map { it to SongMapping.toSong(it) }.groupBy { it.second.key }.values
            .map { copies -> copies.maxWith(compareBy({ it.first.lyricSyncRevision }, { StoredEdit.isIn(it.first) })) }
        adoptEdits(best, onlyMissing = false)
    }

    private fun Database.Session.writeItems(playlistId: Long, songs: List<SyncSong>) {
        val current = readItems(playlistId)
        val merged = songs.map { sync ->
            val tokens: List<SyncCausalToken> = sync.syncMembershipTokens
            Item(SongMapping.toSong(sync), sync.addedAt, tokens.toText(), SyncSong.serializer().pack(sync))
        }.distinctBy { it.key }
        val items = keepLocalOnly(merged, current)
        if (items.size == current.size && items.indices.all { items[it].sameAs(current[it]) }) return
        addMissingSongs(merged.map { it.song })
        val joined = query("SELECT song_key, joined_at FROM playlist_items WHERE playlist_id = ?", playlistId) { it.getText(0) to it.getLong(1) }.toMap()
        execute("DELETE FROM playlist_items WHERE playlist_id = ?", playlistId)
        executeEach(
            "INSERT INTO playlist_items(playlist_id, song_key, position, added_at, joined_at, tokens, sync) VALUES (?, ?, ?, ?, ?, ?, ?)",
            items.withIndex().toList()
        ) { (index, item) -> arrayOf(playlistId, item.key, index + 1L, item.addedAt, joined[item.key] ?: item.addedAt, item.tokens, item.payload) }
    }

    /** 歌单里的本地文件不同步，合并后放回它原来跟着的那首歌后面 */
    private fun keepLocalOnly(merged: List<Item>, current: List<Item>): List<Item> {
        if (current.none { it.isLocalOnly }) return merged
        val keys = merged.mapTo(HashSet()) { it.key }
        val followers = LinkedHashMap<String?, MutableList<Item>>()
        var anchor: String? = null
        for (item in current) {
            if (item.isLocalOnly) followers.getOrPut(anchor) { ArrayList() } += item else if (item.key in keys) anchor = item.key
        }
        return followers[null].orEmpty() + merged.flatMap { listOf(it) + followers[it.key].orEmpty() }
    }

    private fun Database.Session.writeHistory(data: SyncData) {
        val plays = data.recentPlays.map { it to SongMapping.toSong(it.song) }
        addMissingSongs(plays.map { it.second })
        adoptEdits(plays.map { (play, song) -> play.song to song }, onlyMissing = true)
        executeEach(
            "INSERT INTO history(song_key, last_played_at, resume_ms, sync) VALUES (?, ?, ?, ?) " +
                // 同步期间刚放过的歌，本机的时间更新，不能被盖回去
                "ON CONFLICT(song_key) DO UPDATE SET last_played_at = excluded.last_played_at, resume_ms = excluded.resume_ms, sync = excluded.sync " +
                "WHERE excluded.last_played_at >= history.last_played_at",
            plays
        ) { (play, song) -> arrayOf(song.key, play.playedAt, play.resumePositionMs, SyncSong.serializer().pack(play.song)) }
        val deletedAt = data.recentPlayDeletions.associate { it.stableKey() to it.deletedAt }
        if (deletedAt.isEmpty()) return
        val gone = query("SELECT s.payload, h.last_played_at, h.sync FROM history h JOIN songs s ON s.song_key = h.song_key") { row ->
            val song = readSong(row)
            val identity = (row.blobOrNull(2)?.let { SyncSong.serializer().unpack(it) } ?: song?.let(SongMapping::toSync))?.stableKey()
            song?.key?.takeIf { (deletedAt[identity] ?: Long.MIN_VALUE) >= row.getLong(1) }
        }.filterNotNull()
        executeEach("DELETE FROM history WHERE song_key = ?", gone) { arrayOf(it) }
    }

    /** 打开次数和歌单播放次数在同步期间也可能增加，和最新的本机数据再合并一次 */
    private fun Database.Session.writeUsage(data: SyncData) {
        val policy = SyncPlaylistUsageStatsMergePolicy
        val usage = policy.mergePlaylistUsageStats(syncRows(SyncRowKind.USAGE, SyncPlaylistUsageStat.serializer()), data.playlistUsageStats, data.playlistUsageDeletions)
        replaceSyncRows(SyncRowKind.USAGE, SyncPlaylistUsageStat.serializer(), usage, SyncPlaylistUsageStat::playlistKey)
        replaceSyncRows(SyncRowKind.USAGE_DELETION, SyncPlaylistUsageDeletion.serializer(), data.playlistUsageDeletions, SyncPlaylistUsageDeletion::playlistKey)
        val plays = policy.mergeLocalPlaylistPlaybackStats(
            syncRows(SyncRowKind.PLAYLIST_PLAY, SyncLocalPlaylistPlaybackStat.serializer()), data.localPlaylistPlaybackStats
        )
        replaceSyncRows(SyncRowKind.PLAYLIST_PLAY, SyncLocalPlaylistPlaybackStat.serializer(), plays) { it.playlistId.toString() }
        val days = policy.mergeLocalPlaylistPlaybackBuckets(
            syncRows(SyncRowKind.PLAYLIST_PLAY_DAY, SyncLocalPlaylistPlaybackBucket.serializer()), data.localPlaylistPlaybackBuckets
        )
        replaceSyncRows(SyncRowKind.PLAYLIST_PLAY_DAY, SyncLocalPlaylistPlaybackBucket.serializer(), days) { "${it.dayStartAt}|${it.playlistId}" }
    }

    private fun Database.Session.applyStatsClear(clearedAt: Long) {
        if (clearedAt <= statsClearedAt()) return
        setStatsClearedAt(clearedAt)
        // 清空之后又听过的行留着，里面清空前的部分由合并规则扣掉
        execute("DELETE FROM track_stats WHERE last_played_at < ?", clearedAt)
        execute("DELETE FROM day_stats WHERE last_played_at < ?", clearedAt)
    }

    /**
     * 恢复备份时，本机后来清空过的也要回来，所以清空时间退回到备份那时。
     *
     * 只在写入时绕过它不够：下一次同步或者再听一次，恢复的部分又会被当成清空之前的扣掉
     */
    internal suspend fun restoreStatistics(tracks: List<SyncTrackStat>, days: List<SyncPlaybackStatBucket>, clearedAt: Long) {
        database.transaction { reopenStatsClearedAfter(clearedAt) }
        tracks.chunked(PAGE).forEach { page -> database.transaction { mergeTracks(page) } }
        days.chunked(PAGE).forEach { page -> database.transaction { mergeDays(page) } }
        context.notifyChanged()
    }

    // 清空时间每一页都重新读：写到一半时用户可能刚点了清空
    private fun Database.Session.mergeTracks(page: List<SyncTrackStat>) {
        val clearedAt = statsClearedAt()
        for (incoming in page) {
            val current = trackStat(incoming.identityKey)
            val merged = SyncPlaybackStatsMergePolicy.mergeTrack(current, incoming, clearedAt) ?: continue
            if (merged != current) putTrackStat(songKeyOf(merged.identityKey) { SongMapping.toSong(merged) }, merged)
        }
        learnMoods(page.map { it.identityKey }, context.now())
    }

    private fun Database.Session.mergeDays(page: List<SyncPlaybackStatBucket>) {
        val clearedAt = statsClearedAt()
        for (incoming in page) {
            val current = dayStat(incoming.dayStartAt, incoming.identityKey)
            val merged = SyncPlaybackStatsMergePolicy.mergeBucket(current, incoming, clearedAt) ?: continue
            if (merged != current) putDayStat(songKeyOf(merged.identityKey) { SongMapping.toSong(merged) }, merged)
        }
    }

    private fun Database.Session.songKeyOf(identity: String, create: () -> Song): String =
        queryOne("SELECT song_key FROM track_stats WHERE identity = ?", identity) { it.getText(0) }
            ?: create().also { addMissingSongs(listOf(it)) }.key

    // endregion

    private companion object {
        const val PAGE = 256
    }
}

/** 没有单独建表的同步内容，整份存着、原样带着走 */
internal fun Database.Session.carriedSync(): SyncData =
    queryOne("SELECT payload FROM sync_rows WHERE kind = ?", CARRIED) { it.getBlob(0) }?.let { SyncData.serializer().unpack(it) } ?: SyncData(lastModified = 0L)

internal fun Database.Session.putCarriedSync(data: SyncData) =
    execute("INSERT OR REPLACE INTO sync_rows(kind, row_key, payload) VALUES (?, '', ?)", CARRIED, SyncData.serializer().pack(data))

private const val CARRIED = "CARRIED"
