package moe.ouom.neriplayer.core.download.storage.migration.access

import android.content.Context
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournal
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationRequest
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import moe.ouom.neriplayer.core.download.MigrationProgress

// 界面可以读取恢复状态，检查点写入只由下载执行流程负责
class DownloadMigrationCheckpoints(context: Context) {
    private val store = ManagedDownloadMigrationCheckpointStore(context)

    fun readRequest(): ManagedMigrationRequest? = store.readRequest()
    fun readReplacementJournal(): ManagedMigrationReplacementJournal? = store.readReplacementJournal()
    fun readProgress(workId: String): MigrationProgress? = store.readProgress(workId)
}
