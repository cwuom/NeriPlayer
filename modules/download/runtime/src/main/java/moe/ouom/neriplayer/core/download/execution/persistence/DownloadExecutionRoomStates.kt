package moe.ouom.neriplayer.core.download.execution.persistence

import java.util.UUID

internal const val WAITING_STORAGE_MUTATION_OPERATION_STATE = "WAITING_STORAGE_MUTATION"

internal const val OPERATION_QUERY_PAGE_SIZE = 64

internal const val CANCELLATION_QUERY_PAGE_SIZE = 256

internal const val PUMP_QUERY_MAX_ITEMS = 64

internal const val JOURNAL_PAYLOAD_VERSION = 1

internal const val SOURCE_HINT_JSON_CHUNK_LENGTH = 64 * 1024

internal const val SQLITE_IN_QUERY_CHUNK_SIZE = 900

internal const val HOST_ADMISSION_HANDOFF_LEASE_MS = 30_000L

internal val HOST_ADMISSION_PROCESS_TOKEN = UUID.randomUUID().toString()

internal val TERMINAL_STATES = listOf("COMPLETED", "CANCELLED", "INVALID")

internal val ACTIVE_OPERATION_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    WAITING_STORAGE_MUTATION_OPERATION_STATE,
    "RUNNING",
    "COMMITTING",
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "CANCEL_REQUESTED",
    "STOPPED",
    "RETRYABLE",
    "DEGRADED_COMPLETE"
)

internal val REUSABLE_OPERATION_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    "RETRYABLE"
)

/** states that may be closed after a verified, already-present audio hit */
internal val DIRECT_CACHED_COMPLETION_SOURCE_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    "RUNNING",
    "RETRYABLE"
)

/** 共享泵只接管可新开始传输的 operation，core 后的收尾由独立恢复路径处理 */
internal val PUMP_OPERATION_STATES = REUSABLE_OPERATION_STATES

internal val IN_FLIGHT_OPERATION_STATES = listOf(
    "RUNNING",
    "COMMITTING",
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE"
)

/** 旧宿主消失后可交给新进程接管的状态，进程死亡可能让持久日志领先于内存调度器 */
internal val HOST_ADMISSION_HANDOFF_STATES = REUSABLE_OPERATION_STATES +
    IN_FLIGHT_OPERATION_STATES

/** 只有尚未进入执行的任务允许依靠时间租约回收，避免长下载被误释放 */
internal val HOST_ADMISSION_EXPIRABLE_STATES = REUSABLE_OPERATION_STATES

internal val PROGRESS_CHECKPOINT_OPERATION_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    "RUNNING",
    "RETRYABLE",
    "STOPPED",
    WAITING_STORAGE_MUTATION_OPERATION_STATE
)

internal val CANCELABLE_OPERATION_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    WAITING_STORAGE_MUTATION_OPERATION_STATE,
    "RUNNING",
    "STOPPED",
    "RETRYABLE"
)

internal val CANCELLATION_CANDIDATE_OPERATION_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    WAITING_STORAGE_MUTATION_OPERATION_STATE,
    "RUNNING",
    "COMMITTING",
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "CANCEL_REQUESTED",
    "STOPPED",
    "RETRYABLE",
    "DEGRADED_COMPLETE"
)

internal val COMMIT_BOUNDARY_CANCEL_STATES = listOf(
    "COMMITTING",
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE"
)

internal val EXPLICIT_RESUME_SOURCE_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    "RUNNING",
    "COMMITTING",
    "RETRYABLE",
    "STOPPED",
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE"
)

internal val EXPLICIT_STOP_RESTORE_SOURCE_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    "RETRYABLE"
)

internal val CORE_COMMIT_SOURCE_STATES = listOf(
    "COMMITTING"
)

internal val CORE_COMMITTED_STATES = setOf(
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "FINALIZED",
    "DEGRADED_COMPLETE",
    "COMPLETED"
)

internal val CORE_COMMIT_BLOCKED_STATES = setOf(
    "CANCEL_REQUESTED",
    "CANCELLED",
    "STOPPED"
)

internal val CORE_COMMIT_RECOVERY_SOURCE_STATES = setOf(
    WAITING_STORAGE_MUTATION_OPERATION_STATE,
    "RETRYABLE"
)

internal val COMMIT_SOURCE_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    "RUNNING"
)

internal val ROOT_REHOME_OPERATION_STATES = REUSABLE_OPERATION_STATES +
    IN_FLIGHT_OPERATION_STATES +
    listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE)

internal val EXECUTION_CONVERGENCE_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    "RETRYABLE",
    "RUNNING",
    "COMMITTING",
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE"
)

internal val DURABLE_CORE_EXECUTION_STATES = setOf(
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE"
)

internal val MISSING_POST_CORE_ARTIFACT_REOPEN_STATES = listOf(
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE"
)

internal fun executionConvergencePriority(state: String): Int {
    return when (state) {
        "DEGRADED_COMPLETE" -> 8
        "ASSETS_ENRICHING" -> 7
        "CORE_COMMITTED" -> 6
        "COMMITTING" -> 5
        "RUNNING" -> 4
        "RETRYABLE" -> 3
        "QUEUED" -> 2
        "PENDING_QUEUE" -> 1
        else -> 0
    }
}

internal fun shouldRestartOperation(
    existingState: String?,
    requestedState: String,
    userInitiated: Boolean
): Boolean {
    return false
}
