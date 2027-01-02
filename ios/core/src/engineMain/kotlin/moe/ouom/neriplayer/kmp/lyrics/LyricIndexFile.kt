package moe.ouom.neriplayer.kmp.lyrics

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.lyrics.LyricIndex
import moe.ouom.neriplayer.data.local.lyrics.LyricIndexRow
import moe.ouom.neriplayer.kmp.library.createSqliteDriver

/** 歌词索引放在单独的小数据库里：整理时要写很多，不让界面读曲库时排在它后面，丢了也能重建 */
internal class LyricIndexFile(directory: String) {
    private val folder = File(directory)
    private val file = File(folder, "index.db")

    fun bytes(): Long = files().sumOf { it.length() }

    fun clear() = files().forEach { it.delete() }

    fun open(): LyricIndex {
        folder.mkdirs()
        return try {
            openOnce()
        } catch (error: SQLiteException) {
            NPLogger.w(TAG, "Lyric search index is unreadable, rebuilding it", error)
            clear()
            openOnce()
        }
    }

    private fun files(): List<File> = folder.listFiles().orEmpty().filter { it.name.startsWith(file.name) }

    private fun openOnce(): LyricIndex {
        val connection = createSqliteDriver().open(file.path)
        try {
            val version = connection.rows("PRAGMA user_version") { it.getLong(0) }.single()
            if (version != NOT_CREATED && version != VERSION) throw SQLiteException("The index has version $version, not $VERSION")
            if (version == NOT_CREATED) connection.create()
            return OpenIndex(connection, isNew = version == NOT_CREATED)
        } catch (error: SQLiteException) {
            connection.close()
            throw error
        }
    }

    private fun SQLiteConnection.create() {
        // 一首歌的歌词有两三 KB，默认 4 KB 的页常常只放得下一首，近一半空着。要在建第一张表以前设
        execSQL("PRAGMA page_size = 16384")
        execSQL("CREATE TABLE lyric(id INTEGER PRIMARY KEY, key TEXT NOT NULL, stamp INTEGER NOT NULL, body TEXT NOT NULL)")
        execSQL("CREATE UNIQUE INDEX lyric_stamp ON lyric(key, stamp)")
        execSQL("PRAGMA user_version = $VERSION")
    }

    private companion object {
        const val TAG = "LyricIndexFile"

        /** 归一的规则或表结构变了就加一，旧索引整个删掉重建 */
        const val VERSION = 1L

        /** 刚建出来的空文件 */
        const val NOT_CREATED = 0L
    }
}

private class OpenIndex(private val connection: SQLiteConnection, override val isNew: Boolean) : LyricIndex {
    /** 只读索引那棵树，不碰歌词正文 */
    override fun stamps(): Map<String, Long> =
        connection.rows("SELECT key, stamp FROM lyric") { it.getText(0) to it.getLong(1) }.toMap()

    /** 用 instr 而不是 LIKE：歌词里的百分号和下划线不用转义，也不会被当成通配符 */
    override fun find(key: String): Set<String> =
        connection.rows("SELECT key FROM lyric WHERE instr(body, ?) > 0", { it.bindText(1, key) }) { it.getText(0) }.toSet()

    override fun put(rows: List<LyricIndexRow>) = write {
        delete(rows.map { it.key })
        each("INSERT INTO lyric(key, stamp, body) VALUES(?, ?, ?)", rows) { row ->
            bindText(1, row.key)
            bindLong(2, row.stamp)
            bindText(3, row.body)
        }
    }

    override fun remove(keys: Collection<String>) = write { delete(keys) }

    override fun close() = connection.close()

    private fun delete(keys: Collection<String>) = each("DELETE FROM lyric WHERE key = ?", keys) { bindText(1, it) }

    private fun <T> each(sql: String, items: Collection<T>, bind: SQLiteStatement.(T) -> Unit) {
        val statement = connection.prepare(sql)
        try {
            for (item in items) {
                statement.bind(item)
                statement.step()
                statement.reset()
            }
        } finally {
            statement.close()
        }
    }

    private fun write(change: () -> Unit) {
        connection.execSQL("BEGIN IMMEDIATE")
        try {
            change()
            connection.execSQL("COMMIT")
        } catch (error: SQLiteException) {
            try {
                connection.execSQL("ROLLBACK")
            } catch (rollback: SQLiteException) {
                // 有的错误已经自己回滚了，再回滚会报错，要告诉外面的还是原来那个
                error.addSuppressed(rollback)
            }
            throw error
        }
    }
}

private fun <T> SQLiteConnection.rows(sql: String, bind: (SQLiteStatement) -> Unit = {}, read: (SQLiteStatement) -> T): List<T> {
    val statement = prepare(sql)
    return try {
        bind(statement)
        buildList { while (statement.step()) add(read(statement)) }
    } finally {
        statement.close()
    }
}
