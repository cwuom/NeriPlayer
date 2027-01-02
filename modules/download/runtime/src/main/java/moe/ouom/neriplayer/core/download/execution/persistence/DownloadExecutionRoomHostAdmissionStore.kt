package moe.ouom.neriplayer.core.download.execution.persistence

import android.content.Context
import androidx.room.withTransaction
import moe.ouom.neriplayer.core.download.resource.AutomaticDownloadSpace
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.DownloadOperationDao
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal class DownloadExecutionRoomHostAdmissionStore(
    private val access: DownloadExecutionRoomAccess
) {
    internal suspend fun tryAcquireHostAdmissionImpl(
        context: Context,
        operationId: String,
        capacity: Int,
        nowMs: Long = System.currentTimeMillis(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean {
        if (capacity <= 0 || operationId.isBlank()) return false
        val shortOfSpace = AutomaticDownloadSpace.isShort()
        val runsAutomatic = context.currentDownloadNetworkTypeOrNull() == TrafficNetworkType.WIFI && !shortOfSpace
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            // Room 只在主进程使用，其他令牌留下的记录已经无法继续拥有系统宿主
            dao.deleteHostAdmissionsFromOtherProcesses(HOST_ADMISSION_PROCESS_TOKEN)
            dao.deleteExpiredHostAdmissions(
                processToken = HOST_ADMISSION_PROCESS_TOKEN,
                cutoffMs = (nowMs - HOST_ADMISSION_HANDOFF_LEASE_MS).coerceAtLeast(0L),
                states = HOST_ADMISSION_EXPIRABLE_STATES
            )
            val operation = dao.findHeader(operationId) ?: return@withTransaction false
            if (operation.hostProcessToken == HOST_ADMISSION_PROCESS_TOKEN) {
                return@withTransaction true
            }
            if (
                operation.stopRequestedByUser ||
                    operation.state !in HOST_ADMISSION_HANDOFF_STATES
            ) {
                return@withTransaction false
            }
            if (access.hasOtherValidWaitingStorageMutation(database, operation)) {
                return@withTransaction false
            }
            // 选中以后空间才不够的自动下载也要停下，它留在队列里等空间
            if (shortOfSpace && operation.state in PUMP_OPERATION_STATES && dao.isWifiOnly(operationId)) {
                return@withTransaction false
            }
            if (operation.state in PUMP_OPERATION_STATES && (
                    (operation.nextRetryAtMs ?: 0L) > nowMs ||
                        !isNextInQueue(dao, operationId, runsAutomatic)
                    )
            ) {
                return@withTransaction false
            }
            if (dao.countHostAdmissions(HOST_ADMISSION_PROCESS_TOKEN) >= capacity) {
                return@withTransaction false
            }
            dao.setHostAdmission(
                operationId = operationId,
                processToken = HOST_ADMISSION_PROCESS_TOKEN,
                admittedAtMs = nowMs
            ) > 0
        }
    }

    /** 没有 WIFI 或空间不足时，排在前面的自动下载不挡住别的下载 */
    private suspend fun isNextInQueue(dao: DownloadOperationDao, operationId: String, runsAutomatic: Boolean): Boolean {
        val next = dao.findNextUnadmittedForPump(PUMP_OPERATION_STATES, HOST_ADMISSION_PROCESS_TOKEN)
        if (next == null || next == operationId || runsAutomatic || !dao.isWifiOnly(next)) return next == operationId
        return dao.findNextUnadmittedWithoutWifi(PUMP_OPERATION_STATES, HOST_ADMISSION_PROCESS_TOKEN) == operationId
    }

    internal suspend fun releaseHostAdmissionsImpl(
        context: Context,
        operationIds: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) {
        val ids = operationIds.map(String::trim).filter(String::isNotBlank).distinct()
        if (ids.isEmpty()) return
        ids.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { chunk ->
            database.downloadOperationDao().deleteHostAdmissions(chunk)
        }
    }

    internal suspend fun currentHostAdmissionCountImpl(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Int {
        return database.withTransaction {
            val dao = database.downloadOperationDao()
            dao.deleteHostAdmissionsFromOtherProcesses(HOST_ADMISSION_PROCESS_TOKEN)
            dao.deleteExpiredHostAdmissions(
                processToken = HOST_ADMISSION_PROCESS_TOKEN,
                cutoffMs = (nowMs - HOST_ADMISSION_HANDOFF_LEASE_MS).coerceAtLeast(0L),
                states = HOST_ADMISSION_EXPIRABLE_STATES
            )
            dao.countHostAdmissions(HOST_ADMISSION_PROCESS_TOKEN)
        }
    }

    suspend fun releaseHostAdmission(
        context: Context,
        operationId: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) {
        if (operationId.isBlank()) return
        database.downloadOperationDao().deleteHostAdmission(operationId)
    }
}
