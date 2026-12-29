package moe.ouom.neriplayer.kmp.library

import androidx.sqlite.SQLiteStatement
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.protobuf.ProtoBuf
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.LenientJson

/** 曲库几个存储类共用的数据库、时钟和变更通知 */
internal class LibraryContext(
    val database: Database,
    val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    /** 曲库每次变化加一，界面据此重新读取 */
    val revision = MutableStateFlow(0L)

    /** 又放了一首歌、又打开了一张歌单，加一。歌单里的歌没变，列歌的页面不用跟着重新读 */
    val visits = MutableStateFlow(0L)

    /** 听歌时长每写一次加一，不通知。首页回来时看它变没变，决定要不要重新排常听的歌手 */
    @Volatile
    var listened = 0L
        private set

    /** 每次用户改动后加一，自动同步据此安排时间 */
    val edits = MutableStateFlow(0L)

    /** 用户改动歌单、收藏或历史的次数；同步写回前发现它变了，就放弃这次写回 */
    @Volatile
    var mutationVersion = 0L
        private set

    /** 同步期间也允许发生的变化，例如下载完成、播放了一首歌 */
    suspend fun <T> change(block: Database.Session.() -> T): T = database.transaction(block).also { notifyChanged() }

    /** 只记下放过什么、打开过什么 */
    suspend fun <T> log(block: Database.Session.() -> T): T = database.transaction(block).also { visits.update { it + 1 } }

    /** 听歌时长写进去了。[counts] 是算作放了一次 */
    fun noteListening(counts: Boolean) {
        listened++
        if (counts) visits.update { it + 1 }
    }

    /** 会和同步结果冲突的改动。计数在数据库队列里加，和写回时的检查不会交错 */
    suspend fun <T> edit(block: Database.Session.() -> T): T =
        change { block().also { mutationVersion++ } }.also { edits.update { it + 1 } }

    /** 一次改很多首时用。改动照样算数，界面等全部改完再由 [notifyChanged] 刷新 */
    suspend fun <T> editQuietly(block: Database.Session.() -> T): T =
        database.transaction { block().also { mutationVersion++ } }.also { noteChange() }

    /** 有东西要同步，但界面不用刷新 */
    fun noteChange() = edits.update { it + 1 }

    fun notifyChanged() = revision.update { it + 1 }
}

/** 同步相关的记录都用安卓的 protobuf 定义存，比 JSON 小得多，新版本多出来的字段也认得 */
internal fun <T> SerializationStrategy<T>.pack(value: T): ByteArray = ProtoBuf.encodeToByteArray(this, value)

internal fun <T> DeserializationStrategy<T>.unpack(bytes: ByteArray): T? =
    runCatching { ProtoBuf.decodeFromByteArray(this, bytes) }.getOrNull()

internal fun SQLiteStatement.blobOrNull(index: Int): ByteArray? = if (isNull(index)) null else getBlob(index)

internal fun decodeSong(payload: String): Song? =
    runCatching { LenientJson.decodeFromString(Song.serializer(), payload) }.getOrNull()

internal fun readSong(row: SQLiteStatement): Song? = decodeSong(row.getText(0))

private fun songRow(song: Song): Array<Any?> =
    arrayOf(song.key, song.platform.name, song.title, song.artist, song.album, LenientJson.encodeToString(Song.serializer(), song))

/** 模组改过的歌名只拿来显示，存进去的是原来的 */
internal fun Database.Session.saveSongs(songs: List<Song>) {
    val edited = editedKeys()
    writeSongRows(songs.map { shown ->
        val song = ShownLabels.original(shown)
        if (song.key in edited) storedEdit(song.key)?.applyToFresh(song) ?: song else song
    })
}

internal fun Database.Session.writeSongRow(song: Song) = writeSongRows(listOf(song))

/** 局域网房间里的封面放在缓存的这个文件夹里，离开房间就删 */
internal const val ROOM_COVERS = "lan-covers"

/** 房间给的封面存进库里就成了一张打不开的图。库里本来有封面的留着原来那张 */
private fun Database.Session.withoutRoomCover(song: Song): Song {
    val cover = song.coverUrl
    if (cover == null || !cover.startsWith("file://") || "/$ROOM_COVERS/" !in cover) return song
    return song.copy(coverUrl = query("SELECT payload FROM songs WHERE song_key = ?", song.key, map = ::readSong).firstOrNull()?.coverUrl)
}

private fun Database.Session.writeSongRows(songs: List<Song>) = executeEach(
    "INSERT INTO songs(song_key, platform, title, artist, album, payload) VALUES (?, ?, ?, ?, ?, ?) " +
        "ON CONFLICT(song_key) DO UPDATE SET title = excluded.title, artist = excluded.artist, " +
        "album = excluded.album, payload = excluded.payload",
    songs.map { withoutRoomCover(it) }, ::songRow
)

/** 从其他设备同步来的歌只补缺；本机存的可能带着歌手和专辑链接，更完整 */
internal fun Database.Session.addMissingSongs(songs: List<Song>) =
    executeEach("INSERT OR IGNORE INTO songs(song_key, platform, title, artist, album, payload) VALUES (?, ?, ?, ?, ?, ?)", songs, ::songRow)

internal fun Database.Session.value(name: String): String? =
    queryOne("SELECT value FROM key_values WHERE name = ?", name) { it.getText(0) }

internal fun Database.Session.setValue(name: String, value: String?) {
    if (value == null) execute("DELETE FROM key_values WHERE name = ?", name)
    else execute("INSERT INTO key_values(name, value) VALUES (?, ?) ON CONFLICT(name) DO UPDATE SET value = excluded.value WHERE value != excluded.value", name, value)
}

/** 本机在同步数据里的编号，第一次用到时生成 */
internal fun Database.Session.syncDeviceId(): String =
    value(KEY_DEVICE) ?: Uuid.random().toString().also { setValue(KEY_DEVICE, it) }

/** 每首加进歌单的歌领一个永不重复的号；序号和歌单在同一个事务里写，回滚时一起退回 */
internal fun Database.Session.nextMembershipTokens(count: Int): List<SyncCausalToken> {
    if (count <= 0) return emptyList()
    val device = syncDeviceId()
    val last = value(KEY_COUNTER)?.toLongOrNull() ?: 0L
    setValue(KEY_COUNTER, (last + count).toString())
    return List(count) { SyncCausalToken(device, last + 1 + it) }
}

internal fun List<SyncCausalToken>.toText(): String = joinToString("\n") { "${it.deviceId}:${it.counter}" }

internal fun String.toMembershipTokens(): List<SyncCausalToken> = lineSequence().mapNotNull { line ->
    val counter = line.substringAfterLast(':', "").toLongOrNull() ?: return@mapNotNull null
    SyncCausalToken(line.substringBeforeLast(':'), counter)
}.toList()

/** 条数不多、只在同步时整批读写的记录放在同一张表里，按种类区分 */
internal enum class SyncRowKind { SONG_DELETION, PLAY_DELETION, USAGE, USAGE_DELETION, PLAYLIST_PLAY, PLAYLIST_PLAY_DAY }

/** 同一首歌可能既有早期没编号的删除记录，又有带编号的，分两行存才不会互相盖掉 */
internal val SyncPlaylistSongDeletion.rowKey: String get() = if (removedMembershipTokens.isEmpty()) stableKey() else "${stableKey()}|+"

/** 到头了就不再加，免得变成负数 */
internal fun Long.nextMoment(): Long = if (this == Long.MAX_VALUE) this else this + 1

/** 从历史里删掉这首歌的记录可能用哪几个编号。旧版本留下的用的是没有整理过的编号 */
internal fun SyncSong.deletionKeys(): List<String> = listOf(stableKey(), SongIdentity(id, album, mediaUri).stableKey()).distinct()

internal fun <T : Any> Database.Session.syncRows(kind: SyncRowKind, format: DeserializationStrategy<T>): List<T> =
    query("SELECT payload FROM sync_rows WHERE kind = ? ORDER BY row_key", kind.name) { format.unpack(it.getBlob(0)) }.filterNotNull()

internal fun <T : Any> Database.Session.syncRow(kind: SyncRowKind, key: String, format: DeserializationStrategy<T>): T? =
    queryOne("SELECT payload FROM sync_rows WHERE kind = ? AND row_key = ?", kind.name, key) { it.getBlob(0) }?.let { format.unpack(it) }

internal fun <T> Database.Session.putSyncRows(kind: SyncRowKind, format: SerializationStrategy<T>, rows: List<T>, key: (T) -> String) =
    executeEach(PUT_SYNC_ROW, rows) { arrayOf(kind.name, key(it), format.pack(it)) }

/** 换成 [rows] 这些，不在里面的删掉。每次同步都会走到这里，内容没变的不重写 */
internal fun <T> Database.Session.replaceSyncRows(kind: SyncRowKind, format: SerializationStrategy<T>, rows: List<T>, key: (T) -> String) {
    val next = rows.associateBy(key)
    val gone = query("SELECT row_key FROM sync_rows WHERE kind = ?", kind.name) { it.getText(0) }.filterNot(next::containsKey)
    removeSyncRows(kind, gone)
    executeEach(PUT_SYNC_ROW, next.entries.toList()) { (name, row) -> arrayOf(kind.name, name, format.pack(row)) }
}

internal const val PUT_SYNC_ROW =
    "INSERT INTO sync_rows(kind, row_key, payload) VALUES (?, ?, ?) ON CONFLICT(kind, row_key) DO UPDATE SET payload = excluded.payload WHERE payload != excluded.payload"

internal fun Database.Session.removeSyncRows(kind: SyncRowKind, keys: List<String>) =
    executeEach("DELETE FROM sync_rows WHERE kind = ? AND row_key = ?", keys) { arrayOf(kind.name, it) }

private const val KEY_DEVICE = "sync_device_id"
private const val KEY_COUNTER = "sync_counter"

private const val KEY_RESTORED = "restored_playlist:"

/** 记下这张歌单是什么时候从备份里恢复的 */
internal fun Database.Session.noteRestored(id: Long, time: Long) = setValue("$KEY_RESTORED$id", time.toString())

/** 从备份里恢复、现在还在的歌单，值是恢复的时间 */
internal fun Database.Session.restoredPlaylists(): Map<Long, Long> =
    query("SELECT p.id, v.value FROM playlists p JOIN key_values v ON v.name = ? || p.id", KEY_RESTORED) {
        it.getLong(0) to (it.getText(1).toLongOrNull() ?: 0L)
    }.toMap()

private const val KEY_STATS_CLEARED = "stats_cleared_at"
private const val KEY_STATS_EPOCH = "stats_epoch"

/** 这之前的收听统计都清空了 */
internal fun Database.Session.statsClearedAt(): Long = value(KEY_STATS_CLEARED)?.toLongOrNull() ?: 0L

internal fun Database.Session.setStatsClearedAt(time: Long) = setValue(KEY_STATS_CLEARED, time.toString())

/** 新的计数从哪一次清空算起。恢复备份会把清空时间退回去，它不退，旧计数和新计数才分得开 */
internal fun Database.Session.statsEpoch(): Long = maxOf(statsClearedAt(), value(KEY_STATS_EPOCH)?.toLongOrNull() ?: 0L)

internal fun Database.Session.reopenStatsClearedAfter(time: Long) {
    if (statsClearedAt() <= time) return
    setValue(KEY_STATS_EPOCH, statsEpoch().toString())
    setStatsClearedAt(time.coerceAtLeast(0L))
}
