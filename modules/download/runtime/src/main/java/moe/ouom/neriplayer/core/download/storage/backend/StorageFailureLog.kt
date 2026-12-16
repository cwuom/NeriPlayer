package moe.ouom.neriplayer.core.download.storage.backend

import android.os.Environment
import android.os.StatFs
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.describeCauseChain
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageRenameResult
import moe.ouom.neriplayer.data.model.download.storage.StorageTarget
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult

private const val TAG = "NERI-DownloadStorage"

/** 结果对象只带失败类型，返回前补记目录、文件名和剩余空间，上层重抛异常时已经没有这些信息 */
internal fun StorageWriteResult.logWriteFailure(target: StorageTarget): StorageWriteResult {
    val reason = when (val result = this) {
        is StorageWriteResult.Written -> return result
        is StorageWriteResult.ProviderFailure -> result.error.describeCauseChain()
        else -> result.toString()
    }
    NPLogger.w(TAG, "存储写入失败: ${target.describeForLog()}, reason=$reason, freeBytes=${dataPartitionFreeBytes()}")
    return this
}

internal fun StorageRenameResult.logRenameFailure(
    reference: TrustedManagedRef,
    displayName: String
): StorageRenameResult {
    val reason = when (val result = this) {
        is StorageRenameResult.Renamed -> return result
        is StorageRenameResult.ProviderFailure -> result.error.describeCauseChain()
        else -> result.toString()
    }
    NPLogger.w(TAG, "存储重命名失败: source=${reference.reference.describeForLog()}, target=$displayName, reason=$reason")
    return this
}

/** SecurityException 会被折叠成 PermissionLost，折叠前留下系统给出的原因 */
internal fun StorageWriteResult.causedBy(stage: String, error: SecurityException): StorageWriteResult {
    NPLogger.fallback(TAG, "SAF 拒绝写入: stage=$stage", error)
    return this
}

private fun StorageTarget.describeForLog(): String = when (this) {
    is StorageTarget.FileTarget -> "file=$logicalPath"
    is StorageTarget.SafTarget -> "parent=${parent.describeForLog()}, name=$displayName, mime=$mimeType"
}

private fun StorageReference.describeForLog(): String = when (this) {
    is StorageReference.FileRef -> logicalPath
    is StorageReference.SafRef -> "${uri.authority}/${uri.lastPathSegment}"
}

private fun dataPartitionFreeBytes(): Long? =
    runCatching { StatFs(Environment.getDataDirectory().path).availableBytes }.getOrNull()
