package moe.ouom.neriplayer.data.local.refresh

import moe.ouom.neriplayer.data.model.SongItem

internal enum class LocalLibraryFileState { PRESENT, MISSING, UNKNOWN }

/** 判断文件是否还在时需要向系统查询的事实 */
internal interface LocalLibraryStorage {
    /** 有音频权限时才能把「看不到」当成「不存在」 */
    fun canReadAudio(): Boolean
    fun canReadTree(treeUri: String): Boolean
    /** Android 10 的分区存储会让路径检查对存在的文件也返回失败 */
    fun trustsFilePaths(): Boolean
    fun exists(path: String): Boolean
    fun canOpen(path: String): Boolean
    fun isAppPrivate(path: String): Boolean
    /** 其他应用的专属目录看不到内容，不能据此判断文件不存在 */
    fun isRestricted(path: String): Boolean
    /** 内部存储始终视为已挂载 */
    fun isVolumeMounted(path: String): Boolean
    fun mountedVolumes(): Set<String>
    fun openContent(reference: String): LocalLibraryFileState
    fun isMediaStoreReference(reference: String): Boolean
}

/** 只有能确认文件不存在时才给出 [LocalLibraryFileState.MISSING]，拿不准一律保留 */
internal class LocalLibraryFileProbe(
    private val storage: LocalLibraryStorage,
    private val knownVolumes: Set<String>
) {
    private data class ReassignedRow(val reference: String, val confirmed: Boolean)

    private val reassignedRows = HashMap<String, ReassignedRow>()

    fun noteReassignedRow(oldPath: String, reference: String, confirmed: Boolean = true) {
        reassignedRows[oldPath] = ReassignedRow(reference, confirmed)
    }

    private fun canVerifyMediaPath(): Boolean = storage.trustsFilePaths() && storage.canReadAudio()

    fun confirmsMissingPath(path: String): Boolean =
        canVerifyMediaPath() && stateOfPath(path) == LocalLibraryFileState.MISSING

    fun stateOf(song: SongItem): LocalLibraryFileState {
        val path = localLibraryFilePath(song)
        val reference = localLibraryContentReference(song)
        val pathState = path?.let(::stateOfPath)
        if (pathState == LocalLibraryFileState.PRESENT || reference == null) {
            return pathState ?: LocalLibraryFileState.UNKNOWN
        }
        // 已确认编号指向另一个文件，能打开这个编号不能说明原文件仍在
        val row = path?.let(reassignedRows::get)
        if (pathState != null && row != null && row.reference == reference) {
            return if (row.confirmed && canVerifyMediaPath()) pathState else LocalLibraryFileState.UNKNOWN
        }
        return stateOfContent(path, reference, pathState)
    }

    private fun stateOfContent(
        path: String?,
        reference: String,
        pathState: LocalLibraryFileState?
    ): LocalLibraryFileState {
        return when (storage.openContent(reference)) {
            LocalLibraryFileState.PRESENT -> LocalLibraryFileState.PRESENT
            LocalLibraryFileState.MISSING -> pathState.takeIf { it == LocalLibraryFileState.MISSING }
                ?: missingContentState(path, reference)
            LocalLibraryFileState.UNKNOWN -> pathState ?: LocalLibraryFileState.UNKNOWN
        }
    }

    /** 文件打不开时读取标签会退回文件名，不能拿来更新歌单 */
    fun isReadable(song: SongItem): Boolean =
        localLibraryStoredPath(song)?.let(storage::canOpen) == true ||
            localLibraryContentReference(song)?.let(::canReadContent) == true

    fun canReadContent(reference: String): Boolean = storage.openContent(reference) == LocalLibraryFileState.PRESENT

    private fun stateOfPath(path: String): LocalLibraryFileState = when {
        storage.exists(path) -> LocalLibraryFileState.PRESENT
        !storage.isVolumeMounted(path) -> LocalLibraryFileState.UNKNOWN
        storage.isAppPrivate(path) -> LocalLibraryFileState.MISSING
        storage.isRestricted(path) -> LocalLibraryFileState.UNKNOWN
        canVerifyMediaPath() -> LocalLibraryFileState.MISSING
        else -> LocalLibraryFileState.UNKNOWN
    }

    private fun missingContentState(path: String?, reference: String): LocalLibraryFileState {
        val conclusive = when {
            path != null -> storage.isVolumeMounted(path) && !storage.isRestricted(path) &&
                isGranted(reference)
            // 卷卸载后 MediaStore 会隐藏它的全部记录，出现过的卷都在时才能相信记录已删除
            storage.isMediaStoreReference(reference) -> storage.canReadAudio() && knownVolumes.isNotEmpty() &&
                storage.mountedVolumes().containsAll(knownVolumes)
            else -> false
        }
        return if (conclusive) LocalLibraryFileState.MISSING else LocalLibraryFileState.UNKNOWN
    }

    /** 授权失效后有的提供方也报告「文件不存在」，只相信这个地址自己仍有授权时的回答 */
    private fun isGranted(reference: String): Boolean =
        if (storage.isMediaStoreReference(reference)) storage.canReadAudio() else storage.canReadTree(documentGrantOf(reference))
}
