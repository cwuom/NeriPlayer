package moe.ouom.neriplayer.data.local.database

import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** 数据库模块不依赖日志，开库和升级过程交给宿主记录；旧版本升级失败时只有这里知道停在哪一步 */
object UserDatabaseEvents {
    @Volatile
    private var listener: ((message: String, error: Throwable?) -> Unit)? = null

    fun bind(listener: ((message: String, error: Throwable?) -> Unit)?) {
        this.listener = listener
    }

    internal fun report(message: String, error: Throwable? = null) {
        listener?.invoke(message, error)
    }
}

internal object ReportedDatabaseOpen : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) = UserDatabaseEvents.report("User database created")

    override fun onOpen(db: SupportSQLiteDatabase) = UserDatabaseEvents.report("User database opened: version=${db.version}")
}

/** 大量历史数据的升级可能持续数秒，逐步记录耗时才能看出慢在哪个版本 */
internal fun Migration.reported(): Migration = object : Migration(startVersion, endVersion) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val startedAt = System.nanoTime()
        try {
            this@reported.migrate(db)
        } catch (error: Exception) {
            UserDatabaseEvents.report("User database upgrade $startVersion -> $endVersion failed after ${elapsedMs(startedAt)} ms", error)
            throw error
        }
        UserDatabaseEvents.report("User database upgraded $startVersion -> $endVersion in ${elapsedMs(startedAt)} ms")
    }
}

private fun elapsedMs(startedAtNanos: Long): Long = (System.nanoTime() - startedAtNanos) / 1_000_000L
