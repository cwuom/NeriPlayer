package moe.ouom.neriplayer.core.download.storage.migration

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import com.google.common.util.concurrent.ListenableFuture
import java.util.UUID
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

internal fun migrationWorkInfo(
    workId: String,
    state: WorkInfo.State = WorkInfo.State.RUNNING,
    attempts: Int = 0
) = WorkInfo(
    id = UUID.fromString(workId),
    state = state,
    tags = setOf(ManagedDownloadMigrationWorker.WORK_NAME),
    runAttemptCount = attempts
)

internal suspend fun <T> withMigrationWork(
    context: Context,
    vararg work: WorkInfo,
    onQuery: () -> Unit = {},
    block: suspend () -> T
): T {
    val result = mock<ListenableFuture<List<WorkInfo>>>()
    `when`(result.get()).thenAnswer {
        onQuery()
        work.toList()
    }
    val manager = mock(WorkManagerImpl::class.java) {
        throw AssertionError("Unexpected WorkManager call: $it")
    }
    doReturn(result).`when`(manager).getWorkInfosForUniqueWork(ManagedDownloadMigrationWorker.WORK_NAME)

    // 恢复逻辑会切换到 IO 线程，查询结果需要跨线程可见
    val previous = if (WorkManager.isInitialized()) WorkManagerImpl.getInstance(context) else null
    WorkManagerImpl.setDelegate(manager)
    return try {
        block()
    } finally {
        WorkManagerImpl.setDelegate(previous)
    }
}
