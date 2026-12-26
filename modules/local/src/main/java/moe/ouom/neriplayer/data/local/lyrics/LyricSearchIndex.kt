package moe.ouom.neriplayer.data.local.lyrics

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.io.Closeable
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger

/** [body] 是归一后的歌词，[stamp] 变了说明来源改过，要重新读 */
internal class LyricIndexRow(val key: String, val stamp: Long, val body: String)

/**
 * 能搜的歌词文字，一首歌一行，只在搜索时打开，用完就关
 *
 * 放在歌词缓存的目录里，跟着它一起算占用、一起清除；里面的内容都能从原来的歌词重新算出来
 */
internal class LyricSearchIndex private constructor(
    private val database: SQLiteDatabase,
    /** 刚建出来的，里面还是空的 */
    val isNew: Boolean
) : Closeable {
    /** 只读索引那棵树，不碰歌词正文 */
    fun stamps(): Map<String, Long> = database.rawQuery("SELECT key, stamp FROM lyric", null).use { cursor ->
        HashMap<String, Long>(cursor.count * 2).apply {
            while (cursor.moveToNext()) put(cursor.getString(0), cursor.getLong(1))
        }
    }

    /** 用 instr 而不是 LIKE：歌词里的百分号和下划线不用转义，也不会被当成通配符 */
    fun find(key: String): Set<String> =
        database.rawQuery("SELECT key FROM lyric WHERE instr(body, ?) > 0", arrayOf(key)).use { cursor ->
            LinkedHashSet<String>().apply { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    fun put(rows: List<LyricIndexRow>) = write { rows.forEach { replace(it) } }

    fun remove(keys: Collection<String>) = write { keys.forEach { delete(it) } }

    override fun close() = database.close()

    private fun replace(row: LyricIndexRow) {
        delete(row.key)
        database.execSQL("INSERT INTO lyric(key, stamp, body) VALUES(?, ?, ?)", arrayOf<Any>(row.key, row.stamp, row.body))
    }

    private fun delete(key: String) = database.execSQL("DELETE FROM lyric WHERE key = ?", arrayOf(key))

    private fun write(change: () -> Unit) {
        database.beginTransaction()
        try {
            change()
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    companion object {
        private const val TAG = "LyricSearchIndex"

        /** 归一的规则或表结构变了就加一，旧索引整个重建 */
        private const val VERSION = 1

        fun open(directory: File): LyricSearchIndex {
            directory.mkdirs()
            val file = File(directory, "index.db")
            return try {
                openOnce(file)
            } catch (error: SQLiteException) {
                NPLogger.w(TAG, "Lyric search index is unreadable, rebuilding it", error)
                SQLiteDatabase.deleteDatabase(file)
                openOnce(file)
            }
        }

        private fun openOnce(file: File): LyricSearchIndex {
            val database = SQLiteDatabase.openOrCreateDatabase(file, null)
            try {
                val isNew = database.version != VERSION
                if (isNew) database.recreate()
                return LyricSearchIndex(database, isNew)
            } catch (error: SQLiteException) {
                database.close()
                throw error
            }
        }

        private fun SQLiteDatabase.recreate() {
            execSQL("DROP TABLE IF EXISTS lyric")
            // 一首歌的歌词有两三 KB，默认 4 KB 的页常常只放得下一首，近一半空着
            execSQL("PRAGMA page_size = 16384")
            execSQL("VACUUM")
            execSQL("CREATE TABLE lyric(id INTEGER PRIMARY KEY, key TEXT NOT NULL, stamp INTEGER NOT NULL, body TEXT NOT NULL)")
            execSQL("CREATE UNIQUE INDEX lyric_stamp ON lyric(key, stamp)")
            version = VERSION
        }
    }
}
