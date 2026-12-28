package moe.ouom.neriplayer.core.download.storage.tree.cache

import android.net.Uri

internal data class QueriedTreeChild(
    val name: String,
    val documentUri: Uri,
    val sizeBytes: Long?,
    val lastModifiedMs: Long,
    val isDirectory: Boolean,
    /** 提供方没给全标识、名字或类型时为 false，不能凭名字认定它是下载留下的文件 */
    val isIdentified: Boolean = true
)
