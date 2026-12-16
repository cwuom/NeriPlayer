package moe.ouom.neriplayer.core.download.storage.migration.recovery

import moe.ouom.neriplayer.common.logging.logFallback

/** 凭据读不出来时迁移会退回重新扫描或重新复制，表现为重启后又从头开始 */
internal fun <T> Result<T>.logCheckpointFallback(what: String, workId: String): Result<T> =
    logFallback("ManagedDownloadMigrationCheckpoint") { "迁移凭据无法读取，按缺失处理: what=$what, workId=$workId" }
