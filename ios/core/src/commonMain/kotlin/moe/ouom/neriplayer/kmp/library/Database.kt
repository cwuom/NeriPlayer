package moe.ouom.neriplayer.kmp.library

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException

/** 每个平台都用随库自带的同一版 SQLite，行为不随系统版本变 */
internal fun createSqliteDriver(): SQLiteDriver = BundledSQLiteDriver()

/** 数据库和播放记录都不能在主线程上写，给一条专用的串行通道 */
internal expect fun createDatabaseDispatcher(): CoroutineDispatcher

/**
 * 读写都排在 [dispatcher] 这一条串行队列上，所以一个连接就够，也不会出现写锁竞争。
 * 只有同步这种要把整个曲库读一遍的才走 [readAside]，不让界面排在它后面。
 */
internal class Database(
    private val path: String,
    private val driver: SQLiteDriver,
    private val dispatcher: CoroutineDispatcher
) {
    private val connection: SQLiteConnection by lazy {
        driver.open(path).also { opened ->
            opened.execSQL("PRAGMA journal_mode = WAL")
            opened.execSQL("PRAGMA synchronous = NORMAL")
            opened.execSQL("PRAGMA foreign_keys = ON")
            migrate(opened)
        }
    }

    /** “我喜欢的音乐”里的歌变了，在写它的那次事务里调用。参数是改之前和之后的 `song_key`，以及是不是用户自己改的 */
    @Volatile
    var onFavoritesChange: ((before: List<String>, after: List<String>, byUser: Boolean) -> Unit)? = null

    private val memory = HashMap<String, Any>()
    private val asideDispatcher by lazy(::createDatabaseDispatcher)

    suspend fun <T> use(block: Session.() -> T): T = withContext(dispatcher) { runBlock(block) }

    /**
     * 另开一个只读连接来读，期间别的读写照常进行。
     *
     * 看到的是排到队那一刻的样子，和用 [use] 读一样不会漏掉已经在排队的改动，之后的改动则看不到，见 [Aside.isCurrent]
     */
    suspend fun <T> readAside(block: Session.() -> T): Aside<T> {
        var reader: SQLiteConnection? = null
        var changeCount = 0L
        try {
            withContext(dispatcher) {
                runBlock {
                    changeCount = changeCount()
                    val opened = driver.open(path).also { reader = it }
                    opened.execSQL("PRAGMA query_only = ON")
                    opened.execSQL("BEGIN")
                    // 只有 BEGIN 还不算开始读，要真的读一次，看到的内容才定下来
                    Session(opened, null, HashMap()).queryOne("SELECT COUNT(*) FROM sqlite_schema") { it.getLong(0) }
                }
            }
            return withContext(asideDispatcher) { Aside(guarded { Session(checkNotNull(reader), null, HashMap()).block() }, changeCount) }
        } finally {
            reader?.close()
        }
    }

    /** [readAside] 读到的结果 */
    class Aside<T>(val value: T, private val changeCount: Long) {
        /** 读完到现在，库里一行都没有变过 */
        fun isCurrent(session: Session): Boolean = session.changeCount() == changeCount
    }

    /** 中途失败整段回滚，歌单的顺序和内容不会只改一半 */
    suspend fun <T> transaction(block: Session.() -> T): T = withContext(dispatcher) {
        runBlock {
            connection.execSQL("BEGIN IMMEDIATE")
            try {
                block().also { connection.execSQL("COMMIT") }
            } catch (error: Throwable) {
                runCatching { connection.execSQL("ROLLBACK") }
                memory.clear()
                throw error
            }
        }
    }

    private fun <T> runBlock(block: Session.() -> T): T = guarded { Session(connection, onFavoritesChange, memory).block() }

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (error: NeriException) {
        throw error
    } catch (error: Exception) {
        throw NeriException(ErrorKind.STORAGE, "database: ${error.message}", error)
    }

    private fun migrate(connection: SQLiteConnection) {
        val session = Session(connection, null, HashMap())
        val version = session.queryOne("PRAGMA user_version") { it.getLong(0).toInt() } ?: 0
        if (version > MIGRATIONS.size) {
            throw NeriException(ErrorKind.STORAGE, "database version $version is newer than this app")
        }
        for (next in version until MIGRATIONS.size) {
            connection.execSQL("BEGIN IMMEDIATE")
            try {
                MIGRATIONS[next].forEach(connection::execSQL)
                connection.execSQL("PRAGMA user_version = ${next + 1}")
                connection.execSQL("COMMIT")
            } catch (error: Throwable) {
                runCatching { connection.execSQL("ROLLBACK") }
                throw error
            }
        }
    }

    class Session(
        private val connection: SQLiteConnection,
        internal val onFavoritesChange: ((List<String>, List<String>, Boolean) -> Unit)?,
        private val memory: HashMap<String, Any>
    ) {
        /** [read] 读一次就记着，直到 [forget]。只给界面反复来问、读起来又很重的用 */
        @Suppress("UNCHECKED_CAST")
        fun <T : Any> remembered(name: String, read: () -> T): T = memory.getOrPut(name, read) as T

        /** 改了那张表的地方都要叫一声。回滚时会全部忘掉 */
        fun forget(name: String) {
            memory.remove(name)
        }

        fun execute(sql: String, vararg args: Any?) {
            prepared(sql, args) { it.step() }
        }

        fun <T> query(sql: String, vararg args: Any?, map: (SQLiteStatement) -> T): List<T> =
            prepared(sql, args) { statement ->
                buildList { while (statement.step()) add(map(statement)) }
            }

        fun <T : Any> queryOne(sql: String, vararg args: Any?, map: (SQLiteStatement) -> T): T? =
            prepared(sql, args) { statement -> if (statement.step()) map(statement) else null }

        /** 同一条语句反复执行只编译一次，整单导入几千首时差别很大 */
        fun <T> executeEach(sql: String, rows: List<T>, args: (T) -> Array<Any?>) {
            val statement = connection.prepare(sql)
            try {
                for (row in rows) {
                    bind(statement, args(row))
                    statement.step()
                    statement.reset()
                    statement.clearBindings()
                }
            } finally {
                statement.close()
            }
        }

        fun changes(): Int = queryOne("SELECT changes()") { it.getLong(0).toInt() } ?: 0

        /** [block] 有没有真的改动哪一行 */
        fun modifies(block: () -> Unit): Boolean {
            val before = changeCount()
            block()
            return changeCount() != before
        }

        /** 打开以来一共改过多少行 */
        fun changeCount(): Long = queryOne("SELECT total_changes()") { it.getLong(0) } ?: 0L

        private inline fun <T> prepared(sql: String, args: Array<out Any?>, block: (SQLiteStatement) -> T): T {
            val statement = connection.prepare(sql)
            return try {
                bind(statement, args)
                block(statement)
            } finally {
                statement.close()
            }
        }

        private fun bind(statement: SQLiteStatement, args: Array<out Any?>) {
            args.forEachIndexed { index, value ->
                when (value) {
                    null -> statement.bindNull(index + 1)
                    is String -> statement.bindText(index + 1, value)
                    is Long -> statement.bindLong(index + 1, value)
                    is Int -> statement.bindLong(index + 1, value.toLong())
                    is Boolean -> statement.bindLong(index + 1, if (value) 1L else 0L)
                    is ByteArray -> statement.bindBlob(index + 1, value)
                    else -> error("unsupported bind type")
                }
            }
        }
    }

    companion object {
        /** 与安卓相同的系统歌单编号 */
        const val FAVORITES_ID = -1001L
        const val LOCAL_FILES_ID = -1002L

        /** 升级测试用它建出旧版本的库 */
        internal fun schemaForTest(version: Int): List<String> = MIGRATIONS.take(version).flatten()

        /** 只能在末尾追加；已发布的版本不能改 */
        private val MIGRATIONS: List<List<String>> = listOf(
            listOf(
                """CREATE TABLE songs (
                    song_key TEXT NOT NULL PRIMARY KEY,
                    platform TEXT NOT NULL,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    album TEXT NOT NULL,
                    payload TEXT NOT NULL
                )""",
                """CREATE TABLE playlists (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    position INTEGER NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    is_favorites INTEGER NOT NULL DEFAULT 0
                )""",
                """CREATE TABLE playlist_items (
                    playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                    song_key TEXT NOT NULL REFERENCES songs(song_key),
                    position INTEGER NOT NULL,
                    added_at INTEGER NOT NULL,
                    PRIMARY KEY (playlist_id, song_key)
                ) WITHOUT ROWID""",
                "CREATE INDEX playlist_items_order ON playlist_items(playlist_id, position)",
                "CREATE INDEX playlist_items_song ON playlist_items(song_key)",
                """CREATE TABLE history (
                    song_key TEXT NOT NULL PRIMARY KEY REFERENCES songs(song_key),
                    last_played_at INTEGER NOT NULL,
                    play_count INTEGER NOT NULL
                ) WITHOUT ROWID""",
                "CREATE INDEX history_recent ON history(last_played_at DESC)",
                """CREATE TABLE local_songs (
                    song_key TEXT NOT NULL PRIMARY KEY REFERENCES songs(song_key),
                    relative_path TEXT NOT NULL UNIQUE,
                    size_bytes INTEGER NOT NULL,
                    modified_at INTEGER NOT NULL,
                    added_at INTEGER NOT NULL
                ) WITHOUT ROWID""",
                """CREATE TABLE downloads (
                    song_key TEXT NOT NULL PRIMARY KEY REFERENCES songs(song_key),
                    file_name TEXT NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    mime_type TEXT,
                    quality TEXT,
                    completed_at INTEGER NOT NULL
                ) WITHOUT ROWID""",
                """CREATE TABLE lyrics_cache (
                    song_key TEXT NOT NULL PRIMARY KEY,
                    payload TEXT NOT NULL,
                    saved_at INTEGER NOT NULL
                ) WITHOUT ROWID""",
                """CREATE TABLE search_history (
                    query TEXT NOT NULL PRIMARY KEY,
                    searched_at INTEGER NOT NULL
                ) WITHOUT ROWID""",
                """CREATE TABLE key_values (
                    name TEXT NOT NULL PRIMARY KEY,
                    value TEXT NOT NULL
                ) WITHOUT ROWID"""
            ),
            listOf(
                """CREATE TABLE listening (
                    day INTEGER NOT NULL,
                    song_key TEXT NOT NULL REFERENCES songs(song_key),
                    heard_ms INTEGER NOT NULL,
                    play_count INTEGER NOT NULL,
                    PRIMARY KEY (day, song_key)
                ) WITHOUT ROWID""",
                "CREATE INDEX listening_song ON listening(song_key)"
            ),
            // 歌单、历史和统计改成与安卓同步的格式
            listOf(
                "PRAGMA defer_foreign_keys = ON",
                // 歌单编号在各台设备上要通用，原来的自增编号会撞；喜欢是固定编号
                """UPDATE playlist_items SET playlist_id = (
                    SELECT CASE WHEN p.is_favorites = 1 THEN $FAVORITES_ID ELSE (SELECT MAX(created_at) FROM playlists) + p.id END
                    FROM playlists p WHERE p.id = playlist_items.playlist_id
                )""",
                "UPDATE playlists SET id = CASE WHEN is_favorites = 1 THEN $FAVORITES_ID ELSE (SELECT MAX(created_at) FROM playlists) + id END",
                // 顺序改由加入时间决定，按现有顺序补成从新到旧
                """UPDATE playlist_items SET added_at = MAX(1,
                    (SELECT p.updated_at FROM playlists p WHERE p.id = playlist_items.playlist_id) - position)""",
                // tokens 记着这首歌是哪台设备第几次加进来的；sync 是同步来的完整记录，里面有些内容 iOS 不用但不能弄丢
                "ALTER TABLE playlist_items ADD COLUMN tokens TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE playlist_items ADD COLUMN sync BLOB",
                "ALTER TABLE history DROP COLUMN play_count",
                "ALTER TABLE history ADD COLUMN resume_ms INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE history ADD COLUMN sync BLOB",
                """CREATE TABLE playlist_deletions (
                    playlist_id INTEGER NOT NULL PRIMARY KEY,
                    deleted_at INTEGER NOT NULL
                )""",
                """CREATE TABLE sync_rows (
                    kind TEXT NOT NULL,
                    row_key TEXT NOT NULL,
                    payload BLOB NOT NULL,
                    PRIMARY KEY (kind, row_key)
                ) WITHOUT ROWID""",
                """CREATE TABLE track_stats (
                    identity TEXT NOT NULL PRIMARY KEY,
                    song_key TEXT NOT NULL REFERENCES songs(song_key),
                    heard_ms INTEGER NOT NULL,
                    play_count INTEGER NOT NULL,
                    last_played_at INTEGER NOT NULL,
                    payload BLOB NOT NULL
                )""",
                "CREATE INDEX track_stats_song ON track_stats(song_key)",
                """CREATE TABLE day_stats (
                    day_start INTEGER NOT NULL,
                    identity TEXT NOT NULL,
                    local_day INTEGER NOT NULL,
                    song_key TEXT NOT NULL REFERENCES songs(song_key),
                    heard_ms INTEGER NOT NULL,
                    play_count INTEGER NOT NULL,
                    last_played_at INTEGER NOT NULL,
                    payload BLOB NOT NULL,
                    PRIMARY KEY (day_start, identity)
                ) WITHOUT ROWID""",
                "CREATE INDEX day_stats_day ON day_stats(local_day, song_key, heard_ms, play_count, last_played_at)",
                "CREATE INDEX day_stats_song ON day_stats(song_key)",
                """CREATE TABLE saved_collections (
                    source TEXT NOT NULL,
                    id INTEGER NOT NULL,
                    sort_order INTEGER NOT NULL,
                    is_deleted INTEGER NOT NULL,
                    payload BLOB NOT NULL,
                    PRIMARY KEY (source, id)
                ) WITHOUT ROWID""",
                // 高潮和情绪，平台标注和本机分析各占一行；某一项为空表示还没问过，空文本表示问过但没有
                """CREATE TABLE track_insights (
                    song_key TEXT NOT NULL,
                    source TEXT NOT NULL,
                    chorus TEXT,
                    moods TEXT,
                    tags TEXT NOT NULL,
                    bpm INTEGER NOT NULL,
                    audio_ms INTEGER NOT NULL,
                    revision INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (song_key, source)
                ) WITHOUT ROWID""",
                "DROP TABLE listening"
            ),
            listOf(
                // 改过的歌名、封面、歌词和偏移；歌曲不在任何列表里时也要留着，所以不引用 songs
                """CREATE TABLE song_edits (
                    song_key TEXT NOT NULL PRIMARY KEY,
                    payload TEXT NOT NULL
                )"""
            ),
            listOf(
                // added_at 会随手动排序改写，真正加进来的时间另外记
                "ALTER TABLE playlist_items ADD COLUMN joined_at INTEGER NOT NULL DEFAULT 0",
                "UPDATE playlist_items SET joined_at = added_at",
                // 歌单的操作记录；列表只读 summary，撤销时才读 payload
                """CREATE TABLE playlist_changes (
                    id INTEGER NOT NULL PRIMARY KEY,
                    happened_at INTEGER NOT NULL,
                    summary TEXT NOT NULL,
                    payload TEXT NOT NULL
                )"""
            ),
            listOf(
                // 听出来的逐字时间；offset_ms 是第一次换上时这首歌的歌词偏移，还没换上过时为空
                """CREATE TABLE word_timings (
                    id TEXT NOT NULL PRIMARY KEY,
                    payload TEXT NOT NULL,
                    offset_ms INTEGER,
                    used_at INTEGER NOT NULL
                ) WITHOUT ROWID""",
                "CREATE INDEX word_timings_recent ON word_timings(used_at)",
                // 用户选了按歌声重新校准的歌词，按内容记
                """CREATE TABLE retimed_lyrics (
                    fingerprint TEXT NOT NULL PRIMARY KEY,
                    chosen_at INTEGER NOT NULL
                ) WITHOUT ROWID"""
            ),
            listOf(
                // 专辑归类要用的标签。修改时间归零，下次扫描时每个文件都重新读一遍
                "ALTER TABLE local_songs ADD COLUMN album_artist TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE local_songs ADD COLUMN year INTEGER NOT NULL DEFAULT 0",
                "UPDATE local_songs SET modified_at = 0"
            ),
            listOf(
                // 为 1 时用户要留着歌词自带的时间，始终校准开着也不动它；一份歌词只记最后一次的选择
                "ALTER TABLE retimed_lyrics ADD COLUMN keeps INTEGER NOT NULL DEFAULT 0"
            ),
            listOf(
                // 每首歌放过哪几份声音。文件归流缓存管，被清掉了这里也不用改，用的时候再去看还在不在
                """CREATE TABLE kept_audio (
                    song_key TEXT NOT NULL,
                    cache_key TEXT NOT NULL,
                    payload TEXT NOT NULL,
                    used_at INTEGER NOT NULL,
                    PRIMARY KEY (song_key, cache_key)
                ) WITHOUT ROWID""",
                "CREATE INDEX kept_audio_recent ON kept_audio(used_at)"
            ),
            listOf(
                // 按歌词找歌时要列出存过哪些。时间排在几十 KB 的歌词后面，没有索引就得把每份歌词整个翻过去
                "CREATE INDEX lyrics_cache_recent ON lyrics_cache(saved_at)"
            )
        )
    }
}
