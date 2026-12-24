package moe.ouom.neriplayer.core.download.storage.recovery

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootUnavailableException

// 目录能列出文件时，单个文档也可能无法读取。只在后台恢复的边界放弃本次操作，不能把读取失败当成文件缺失
internal inline fun <T> tryDownloadStorageRecovery(operation: String, block: () -> T): T? {
    return try {
        block()
    } catch (error: Exception) {
        if (error !is SecurityException && error !is IOException && error !is ManagedDownloadRootUnavailableException) {
            throw error
        }
        NPLogger.w(TAG, "${operation}时无法访问下载文件，保留到下次恢复: ${error.javaClass.simpleName}")
        null
    }
}
