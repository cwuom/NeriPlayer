package moe.ouom.neriplayer.kmp.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import moe.ouom.neriplayer.data.model.sync.SyncLocalPlaylistPlaybackBucket
import moe.ouom.neriplayer.data.model.sync.SyncLocalPlaylistPlaybackStat
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackCounterShard
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackHourTotal
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackHours
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.model.sync.mergeRecordedPlaybackDates
import moe.ouom.neriplayer.data.sync.merge.stats.SyncPlaybackCounterArithmetic.add
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.ListeningSession

/** 听歌统计，口径和存储格式都与安卓一致，两边的数据可以直接合并 */
internal class ListeningStore(private val context: LibraryContext) {
    private val database get() = context.database

    /**
     * 听歌途中每半分钟写一次，算作一次播放时才通知界面，免得列表跟着反复重读。
     *
     * 一次播放听满 30 秒算播放一次；没听满，但累计时长又凑满一整首，也算一次
     */
    suspend fun record(shown: Song, heardMs: Long, session: ListeningSession) {
        if (heardMs <= 0) return
        val song = ShownLabels.original(shown)
        val (isRenewed, counts) = database.transaction {
            val isRenewed = renewSong(song)
            val writer = Writer(this, song, context.now())
            val previous = writer.track()
            val sessionMs = session.heardMs + heardMs
            val counts = !session.counted && (sessionMs >= COUNTED_AFTER_MS || completesAnotherPass(previous, song, heardMs))
            writer.add(previous, heardMs, plays = if (counts) 1 else 0)
            if (counts) countForPlaylist(session.playlistId, song.key, writer)
            session.heardMs = sessionMs
            session.counted = session.counted || counts
            isRenewed to counts
        }
        context.noteListening(counts)
        if (isRenewed) context.notifyChanged()
    }

    private fun completesAnotherPass(previous: SyncTrackStat?, song: Song, heardMs: Long): Boolean {
        if (previous == null) return false
        val duration = song.durationMs.takeIf { it > 0 } ?: previous.durationMs
        return (previous.totalListenMs + heardMs) / maxOf(duration, 1) > previous.totalListenMs / maxOf(previous.durationMs, 1)
    }

    /** 队列里可能混着后来插进去的歌，只有真在那张歌单里的才算它的 */
    private fun Database.Session.countForPlaylist(playlistId: Long, songKey: String, writer: Writer) {
        val belongs = when (playlistId) {
            0L -> false
            Database.LOCAL_FILES_ID -> queryOne("SELECT 1 FROM local_songs WHERE song_key = ?", songKey) { true } == true
            else -> queryOne("SELECT 1 FROM playlist_items WHERE playlist_id = ? AND song_key = ?", playlistId, songKey) { true } == true
        }
        if (!belongs) return
        val at = writer.playedAt
        val stat = syncRow(SyncRowKind.PLAYLIST_PLAY, playlistId.toString(), SyncLocalPlaylistPlaybackStat.serializer())
            ?: SyncLocalPlaylistPlaybackStat(playlistId)
        val total = stat.copy(
            totalPlayCount = add(stat.totalPlayCount, 1L), lastPlayedAt = maxOf(stat.lastPlayedAt, at),
            firstPlayedAt = earliest(stat.firstPlayedAt, at), counterShards = stat.counterShards.adding(writer.device, 0L, 0L, 1, at)
        )
        putSyncRows(SyncRowKind.PLAYLIST_PLAY, SyncLocalPlaylistPlaybackStat.serializer(), listOf(total)) { playlistId.toString() }
        val day = localDayStart(at)
        val bucket = syncRow(SyncRowKind.PLAYLIST_PLAY_DAY, "$day|$playlistId", SyncLocalPlaylistPlaybackBucket.serializer())
            ?: SyncLocalPlaylistPlaybackBucket(day, playlistId)
        val daily = bucket.copy(
            playCount = add(bucket.playCount, 1L), lastPlayedAt = maxOf(bucket.lastPlayedAt, at),
            firstPlayedAt = earliest(bucket.firstPlayedAt, at), counterShards = bucket.counterShards.adding(writer.device, 0L, 0L, 1, at)
        )
        putSyncRows(SyncRowKind.PLAYLIST_PLAY_DAY, SyncLocalPlaylistPlaybackBucket.serializer(), listOf(daily)) { "$day|$playlistId" }
    }

    /** [range] 为空表示全部 */
    suspend fun report(range: ListeningRange?, limit: Int, order: ListeningOrder = ListeningOrder.TIME): ListeningReport {
        val today = localDay(context.now())
        val source = database.use {
            ListeningSource(
                today = today,
                range = range,
                daily = query("SELECT local_day, SUM(heard_ms) FROM day_stats GROUP BY local_day") { it.getLong(0) to it.getLong(1) }.toMap(),
                total = total(range),
                songs = if (order == ListeningOrder.FIRST) withFirstPlay(heard(range), range) else heard(range),
                hours = hours(range),
                firstPlayedAt = if (range != null) null else firstPlayedAt()
            )
        }
        return listeningReport(source, limit, order)
    }

    /** 这段日子听过的歌，听得久的在前；[range] 为空表示全部 */
    suspend fun heardSongs(range: ListeningRange?): List<ListenedSong> = database.use { heard(range) }

    /** 听过而且有情绪记录的歌，已经不在任何歌单里的也算 */
    suspend fun heardWithMood(): List<Song> = database.readAside {
        query(
            "SELECT s.payload FROM songs s WHERE s.song_key IN (SELECT song_key FROM track_insights) AND " +
                "EXISTS (SELECT 1 FROM track_stats l WHERE l.song_key = s.song_key AND $STILL_THERE)",
            map = ::readSong
        ).filterNotNull()
    }.value

    /** 这段时间反复听的歌，按播放次数排；听得太少的不算，否则刚点开几首就会占满榜单 */
    suspend fun hotSongs(span: Int, minimumMs: Long): List<ListenedSong> =
        localDay(context.now()).let { today -> database.use { heard(ListeningRange(today - span + 1, today)) } }
            .filter { it.playCount > 0 && it.heardMs >= minimumMs }
            .sortedWith(
                compareByDescending<ListenedSong> { it.playCount }.thenByDescending { it.heardMs }
                    .thenByDescending { it.lastPlayedAt }.thenBy { it.song.key }
            )

    suspend fun record(song: Song): SongRecord? = records(listOf(song)).single()

    // region 一页一页地读

    /** 数字和 [report] 里的一样，跳过前 [after] 首 */
    suspend fun songs(range: ListeningRange?, order: ListeningOrder, after: Int, limit: Int): List<ListenedSong> = database.use {
        if (order == ListeningOrder.FIRST) return@use withFirstPlay(heard(range), range).sortedBy(order).drop(after).take(limit)
        withFirstPlay(heard(range).sortedBy(order).drop(after).take(limit), range)
    }

    suspend fun artists(range: ListeningRange?, order: ListeningOrder): List<ListenedGroup> = rankable(range, order).artists(order)

    suspend fun albums(range: ListeningRange?, order: ListeningOrder): List<ListenedGroup> = rankable(range, order).albums(order)

    private suspend fun rankable(range: ListeningRange?, order: ListeningOrder): List<ListenedSong> =
        database.use { heard(range).let { if (order == ListeningOrder.FIRST) withFirstPlay(it, range) else it } }

    /** 哪天听了哪首，最近的在前。早期没按天记的不在里面 */
    suspend fun daySongs(range: ListeningRange?, after: Int, limit: Int): List<ListenedDaySong> = database.use {
        query(
            "SELECT s.payload, l.local_day, SUM(l.heard_ms), SUM(l.play_count), MAX(l.last_played_at) FROM day_stats l JOIN songs s ON s.song_key = l.song_key " +
                "WHERE ${days(range)} AND (l.heard_ms > 0 OR l.play_count > 0) AND $STILL_THERE " +
                "GROUP BY l.local_day, l.song_key ORDER BY l.local_day DESC, MAX(l.last_played_at) DESC, l.song_key LIMIT ? OFFSET ?", limit, after
        ) { row ->
            readSong(row)?.let { ListenedDaySong(row.getLong(1), ListenedSong(it, row.getLong(2), row.getLong(3).toInt(), row.getLong(4))) }
        }.filterNotNull().map { ListenedDaySong(it.day, withFirstPlay(listOf(it.listened), ListeningRange(it.day, it.day)).single()) }
    }

    suspend fun days(range: ListeningRange?, after: Int, limit: Int): List<ListenedDay> = database.use {
        query(
            "SELECT l.local_day, COUNT(DISTINCT l.song_key), SUM(l.play_count), SUM(l.heard_ms) FROM day_stats l " +
                "WHERE ${days(range)} AND (l.heard_ms > 0 OR l.play_count > 0) GROUP BY l.local_day ORDER BY l.local_day DESC LIMIT ? OFFSET ?", limit, after
        ) { ListenedDay(it.getLong(0), it.getLong(1).toInt(), it.getLong(2).toInt(), it.getLong(3)) }
    }

    /** 这段日子里第一次听歌是什么时候 */
    suspend fun firstPlay(range: ListeningRange?): Long? = database.use {
        if (range == null) firstPlayedAt()
        else query("SELECT l.payload FROM day_stats l WHERE ${days(range)}") { DayFirstPlayOnly.serializer().unpack(it.getBlob(0))?.firstPlayedAt ?: 0L }
            .filter { it > 0 }.minOrNull()
    }

    /** 和 [songs] 一一对应，没听过的是 null。删掉的重复文件算在留下的那首上，所以一首歌可能有几份 */
    suspend fun records(songs: List<Song>): List<SongRecord?> = database.use {
        songs.map { song ->
            query("SELECT payload FROM track_stats WHERE identity = ? OR song_key = ?", SongMapping.identityKey(song), song.key) {
                SyncTrackStat.serializer().unpack(it.getBlob(0))
            }.filterNotNull().map { SongRecord(it.firstPlayedAt, it.lastPlayedAt, it.playCount, it.totalListenMs) }.reduceOrNull { all, one ->
                SongRecord(earliest(all.firstPlayedAt, one.firstPlayedAt), maxOf(all.lastPlayedAt, one.lastPlayedAt), all.playCount + one.playCount, all.heardMs + one.heardMs)
            }
        }
    }

    // endregion

    private fun days(range: ListeningRange?): String = if (range == null) "1" else "l.local_day BETWEEN ${range.first} AND ${range.last}"

    /** 看全部时用每首歌的总账，里面有早期没按天记的部分 */
    private fun ledger(range: ListeningRange?): Pair<String, String> =
        (if (range == null) "track_stats" else "day_stats") to days(range)

    private fun Database.Session.total(period: ListeningRange?): ListeningTotal {
        val (table, range) = ledger(period)
        return queryOne("SELECT COALESCE(SUM(l.heard_ms), 0), COALESCE(SUM(l.play_count), 0) FROM $table l WHERE $range") {
            ListeningTotal(it.getLong(0), it.getLong(1).toInt())
        } ?: ListeningTotal(0, 0)
    }

    private fun Database.Session.heard(period: ListeningRange?): List<ListenedSong> {
        val (table, range) = ledger(period)
        return query(
            "SELECT s.payload, SUM(l.heard_ms), SUM(l.play_count), MAX(l.last_played_at) FROM $table l JOIN songs s ON s.song_key = l.song_key " +
                "WHERE $range AND $STILL_THERE " +
                "GROUP BY l.song_key ORDER BY SUM(l.heard_ms) DESC, SUM(l.play_count) DESC, s.title"
        ) { row -> readSong(row)?.let { ListenedSong(it, row.getLong(1), row.getLong(2).toInt(), row.getLong(3)) } }.filterNotNull()
    }

    private fun Database.Session.hours(period: ListeningRange?): List<Long> {
        val totals = LongArray(24)
        query("SELECT payload FROM day_stats WHERE local_day BETWEEN ? AND ?", period?.first ?: Long.MIN_VALUE, period?.last ?: Long.MAX_VALUE) { it.getBlob(0) }.forEach { bytes ->
            HoursOnly.serializer().unpack(bytes)?.hourlyTotals?.forEach { if (it.localHour in 0..23) totals[it.localHour] += it.totalListenMs }
        }
        return totals.toList()
    }

    /** 首次播放的时间只记在每行的内容里，只有按它排的时候才逐行解开 */
    private fun Database.Session.withFirstPlay(songs: List<ListenedSong>, period: ListeningRange?): List<ListenedSong> {
        val (table, range) = ledger(period)
        val first = HashMap<String, Long>()
        val few = songs.map { it.song.key }.takeIf { it.size <= MAX_KEYS }
        val wanted = few?.let { " AND l.song_key IN (${it.joinToString(",") { "?" }})" }.orEmpty()
        query("SELECT l.song_key, l.payload FROM $table l WHERE $range$wanted", *few.orEmpty().toTypedArray()) { it.getText(0) to it.getBlob(1) }.forEach { (key, bytes) ->
            val at = if (period == null) FirstPlayOnly.serializer().unpack(bytes)?.firstPlayedAt else DayFirstPlayOnly.serializer().unpack(bytes)?.firstPlayedAt
            if (at != null && at > 0) first[key] = minOf(first[key] ?: at, at)
        }
        return songs.map { it.copy(firstPlayedAt = first[it.song.key] ?: 0) }
    }

    private fun Database.Session.firstPlayedAt(): Long? =
        query("SELECT payload FROM track_stats") { FirstPlayOnly.serializer().unpack(it.getBlob(0))?.firstPlayedAt ?: 0L }.filter { it > 0 }.minOrNull()

    /** 早期的数据只有总账，说不清是哪天听的 */
    suspend fun hasUndatedListening(): Boolean = database.use {
        total(null).heardMs > (queryOne("SELECT COALESCE(SUM(heard_ms), 0) FROM day_stats") { it.getLong(0) } ?: 0L)
    }

    /** 这段日子听过的歌里，最早一次是哪天听的，可能比这段日子还早 */
    suspend fun earliestDay(range: ListeningRange?): Long? = database.use {
        val heard = if (range == null) "" else " WHERE song_key IN (SELECT song_key FROM day_stats WHERE local_day BETWEEN ${range.first} AND ${range.last})"
        query("SELECT payload FROM track_stats$heard") { FirstPlayOnly.serializer().unpack(it.getBlob(0))?.firstPlayedAt ?: 0L }.filter { it > 0 }.minOrNull()
    }?.let(::localDay)

    /** 清空的时刻也会同步出去，其他设备在那之前的统计一起清掉 */
    suspend fun clear() = context.edit {
        listOf("track_stats", "day_stats").forEach { execute("DELETE FROM $it") }
        setStatsClearedAt(context.now())
    }

    private companion object {
        const val COUNTED_AFTER_MS = 30_000L
        const val MAX_KEYS = 500

        /** 已经删掉的本地文件仍计入时长，但不出现在可以点开播放的榜单里 */
        const val STILL_THERE = "(s.platform != 'LOCAL' OR l.song_key IN (SELECT song_key FROM local_songs))"
    }

    /** 只解出需要的一个字段，几万行也很快 */
    @Serializable
    private class HoursOnly(@ProtoNumber(19) val hourlyTotals: List<SyncPlaybackHourTotal> = emptyList())

    @Serializable
    private class FirstPlayOnly(@ProtoNumber(8) val firstPlayedAt: Long = 0L)

    @Serializable
    private class DayFirstPlayOnly(@ProtoNumber(9) val firstPlayedAt: Long = 0L)

    /** 把一段收听时间记到这首歌的总账和每天的账上 */
    private class Writer(private val session: Database.Session, private val song: Song, at: Long) {
        private val identity = SongMapping.identityKey(song)
        private val sync = SongMapping.toSync(song)
        private val epoch = session.statsEpoch()
        val device = session.syncDeviceId()
        val playedAt = maxOf(at, epoch)

        fun track(): SyncTrackStat? = session.trackStat(identity)

        fun add(previous: SyncTrackStat?, heardMs: Long, plays: Int) {
            val old = previous ?: SyncTrackStat(identityKey = identity)
            session.putTrackStat(song.key, old.copy(
                name = song.title, artist = song.artist, album = sync?.album ?: song.album, id = sync?.id ?: 0L, albumId = sync?.albumId ?: 0L,
                coverUrl = sync?.coverUrl ?: old.coverUrl, durationMs = song.durationMs.takeIf { it > 0 } ?: old.durationMs, mediaUri = sync?.mediaUri,
                totalListenMs = add(old.totalListenMs, heardMs), playCount = add(old.playCount, plays),
                firstPlayedAt = earliest(old.firstPlayedAt, playedAt), lastPlayedAt = maxOf(old.lastPlayedAt, playedAt),
                counterShards = old.counterShards.adding(device, epoch, heardMs, plays, playedAt)
            ))
            // 跨过零点的那一段，零点前的记到前一天，播放次数算在结束的这天
            val today = localDayStart(playedAt)
            val todayMs = minOf(heardMs, playedAt - today)
            addToDay(today, playedAt, todayMs, plays)
            if (todayMs < heardMs) addToDay(localDayStart(today - 1), today - 1, heardMs - todayMs, plays = 0)
        }

        private fun addToDay(day: Long, endedAt: Long, heardMs: Long, plays: Int) {
            val date = localDate(localDay(day))
            val old = session.dayStat(day, identity)
            val base = old ?: SyncPlaybackStatBucket(dayStartAt = day, identityKey = identity)
            // 已有的计数没写日期时，新的一段证明不了整行是哪天，只能继续空着
            val recorded = if (old != null && old.recordedLocalDate == null) null else mergeRecordedPlaybackDates(old?.recordedLocalDate, date)
            session.putDayStat(song.key, base.copy(
                name = song.title, artist = song.artist, album = sync?.album ?: song.album, id = sync?.id ?: 0L, albumId = sync?.albumId ?: 0L,
                coverUrl = sync?.coverUrl ?: base.coverUrl, durationMs = song.durationMs.takeIf { it > 0 } ?: base.durationMs, mediaUri = sync?.mediaUri,
                totalListenMs = add(base.totalListenMs, heardMs), playCount = add(base.playCount, plays),
                firstPlayedAt = earliest(base.firstPlayedAt, endedAt), lastPlayedAt = maxOf(base.lastPlayedAt, endedAt),
                counterShards = base.counterShards.adding(device, epoch, heardMs, plays, endedAt, date),
                recordedLocalDate = recorded,
                hourlyTotals = base.hourlyTotals.addingHours(device, epoch, day, endedAt - heardMs, endedAt)
            ))
        }
    }
}

internal fun Database.Session.trackStat(identity: String): SyncTrackStat? =
    queryOne("SELECT payload FROM track_stats WHERE identity = ?", identity) { it.getBlob(0) }?.let { SyncTrackStat.serializer().unpack(it) }

internal fun Database.Session.putTrackStat(songKey: String, stat: SyncTrackStat) = execute(
    "INSERT OR REPLACE INTO track_stats(identity, song_key, heard_ms, play_count, last_played_at, payload) VALUES (?, ?, ?, ?, ?, ?)",
    stat.identityKey, songKey, stat.totalListenMs, stat.playCount, stat.lastPlayedAt, SyncTrackStat.serializer().pack(stat)
)

internal fun Database.Session.dayStat(day: Long, identity: String): SyncPlaybackStatBucket? =
    queryOne("SELECT payload FROM day_stats WHERE day_start = ? AND identity = ?", day, identity) { it.getBlob(0) }
        ?.let { SyncPlaybackStatBucket.serializer().unpack(it) }

internal fun Database.Session.putDayStat(songKey: String, bucket: SyncPlaybackStatBucket) = execute(
    "INSERT OR REPLACE INTO day_stats(day_start, identity, local_day, song_key, heard_ms, play_count, last_played_at, payload) " +
        "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    bucket.dayStartAt, bucket.identityKey, bucket.recordedLocalDate?.let(::dayOfDate) ?: localDay(bucket.dayStartAt), songKey,
    bucket.totalListenMs, bucket.playCount, bucket.lastPlayedAt, SyncPlaybackStatBucket.serializer().pack(bucket)
)

/** 每台设备只改自己那一份计数，合并时才不会互相覆盖 */
private fun List<SyncPlaybackCounterShard>.adding(
    device: String, epoch: Long, heardMs: Long, plays: Int, at: Long, date: String? = null
): List<SyncPlaybackCounterShard> {
    val old = firstOrNull { it.deviceId == device && it.epochStartedAt == epoch }
    val base = old ?: SyncPlaybackCounterShard(deviceId = device, epochStartedAt = epoch)
    val recorded = if (old != null && old.recordedLocalDate == null) null else mergeRecordedPlaybackDates(old?.recordedLocalDate, date)
    return filterNot { it === old } + base.copy(
        totalListenMs = add(base.totalListenMs, heardMs), playCount = add(base.playCount, plays),
        firstPlayedAt = earliest(base.firstPlayedAt, at), lastPlayedAt = maxOf(base.lastPlayedAt, at), recordedLocalDate = recorded
    )
}

private fun List<SyncPlaybackHourTotal>.addingHours(device: String, epoch: Long, day: Long, start: Long, end: Long): List<SyncPlaybackHourTotal> {
    val slots = associateByTo(mutableMapOf()) { it.slotKey }
    for (hour in localHours(start, end)) {
        val slot = SyncPlaybackHourTotal(device, epoch, maxOf(day, hour.startsAt), hour.hour, hour.durationMs)
        slots[slot.slotKey] = slot.copy(totalListenMs = add(slots[slot.slotKey]?.totalListenMs ?: 0L, slot.totalListenMs))
    }
    return SyncPlaybackHours.merge(slots.values.toList())
}

private fun earliest(left: Long, right: Long): Long = if (left <= 0) right else minOf(left, right)
