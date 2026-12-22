package moe.ouom.neriplayer.core.download.storage.backend

import android.content.Context
import android.net.Uri
import moe.ouom.neriplayer.common.logging.NPLogger

internal const val SAF_UNRESOLVED_BACKUP_SUFFIX = ".unresolved"

/** 写入失败后无法证明目标名下文档归属：上层不能再按目标引用删除它 */
internal class SafReplacementUnresolvedException(message: String) : IllegalStateException(message)

internal fun Throwable.hasUnresolvedSafReplacement(): Boolean {
    val seen = HashSet<Throwable>()
    val pending = ArrayDeque<Throwable>().apply { add(this@hasUnresolvedSafReplacement) }
    while (pending.isNotEmpty()) {
        val error = pending.removeFirst()
        if (!seen.add(error)) continue
        if (error is SafReplacementUnresolvedException) return true
        error.cause?.let(pending::add)
        error.suppressed.forEach(pending::add)
    }
    return false
}

internal enum class SafTargetNameState { Free, Taken, Unknown, PermissionLost }

internal data class SafReplacementRestorePlan(
    val restoreBackup: Boolean,
    val quarantineBackup: Boolean,
    val unresolved: Boolean,
    val protectBackup: Boolean = false
)

/**
 * 自己的文档都删掉以后，按目标名的状态决定备份怎么处理。只有确认空着才改回原名；
 * 被占或不确定时备份另存、写入报告为“归属不明”
 */
internal fun planSafReplacementRestore(
    hasBackup: Boolean,
    targetName: SafTargetNameState
): SafReplacementRestorePlan = when (targetName) {
    SafTargetNameState.Free -> SafReplacementRestorePlan(
        restoreBackup = hasBackup,
        quarantineBackup = false,
        unresolved = false
    )
    // 名字被占：备份改名另存，清理和核对都不再认它
    SafTargetNameState.Taken -> SafReplacementRestorePlan(
        restoreBackup = false,
        quarantineBackup = hasBackup,
        unresolved = true
    )
    // 列不完整只是暂时看不清：备份原名留着并记入保护清单，下次写入前列清楚了再决定恢复还是保留
    SafTargetNameState.Unknown, SafTargetNameState.PermissionLost -> SafReplacementRestorePlan(
        restoreBackup = false,
        quarantineBackup = false,
        unresolved = true,
        protectBackup = hasBackup
    )
}

/**
 * SAF 替换失败、目标名下文档归属不明时留下的旧内容备份。只靠文件名表达"别删"不够：
 * 改名可能失败，列举可能暂时不完整。这里把备份的 URI 记在应用私有目录里，
 * 写入前的备份核对看到记录过的备份不会删除，确认目标名空着后才恢复并移出清单
 */
internal class SafProtectedBackupStore(private val file: java.io.File) {
    private val lock = Any()
    /** 没能落盘的保护：本进程内照样生效，下一次 protect/release 时再尝试写进清单 */
    private val unpersisted = linkedSetOf<String>()

    /**
     * 清单读不出来时不覆盖它：原记录还在文件里，读取恢复后照样生效。返回这条保护是否确实落盘；
     * 没落盘时本进程内仍按受保护处理，调用方应再用改名等不依赖清单的方式留住备份
     */
    fun protect(uri: Uri): Boolean = synchronized(lock) {
        val key = uri.toString()
        val current = readLocked()
        val persisted = when {
            current == null -> false
            key in current && unpersisted.isEmpty() -> true
            else -> writeLocked(current + unpersisted + key)
        }
        if (persisted) unpersisted.clear() else unpersisted += key
        persisted
    }

    fun release(uri: Uri) {
        synchronized(lock) {
            unpersisted -= uri.toString()
            val current = readLocked() ?: return
            if (uri.toString() !in current) return
            writeLocked(current - uri.toString())
        }
    }

    /** 读不出清单时按"受保护"处理：宁可留下备份，也不误删 */
    fun isProtected(uri: Uri): Boolean = synchronized(lock) {
        uri.toString() in unpersisted || readLocked()?.contains(uri.toString()) ?: true
    }

    fun hasAny(): Boolean = synchronized(lock) { unpersisted.isNotEmpty() || readLocked()?.isNotEmpty() ?: true }

    /** 只有明确的"文件不存在"才算空清单；File.exists() 在查询出错时也会返回 false，不能用它判断 */
    private fun readLocked(): Set<String>? = try {
        java.nio.file.Files.readAllLines(file.toPath(), Charsets.UTF_8).filter(String::isNotBlank).toSet()
    } catch (_: java.nio.file.NoSuchFileException) {
        emptySet()
    } catch (error: Exception) {
        NPLogger.e("SafStorageBackend", "受保护备份清单读取失败", error)
        null
    }

    private fun writeLocked(entries: Set<String>): Boolean {
        return runCatching {
            file.parentFile?.mkdirs()
            val temporary = java.io.File(file.parentFile, file.name + ".tmp")
            java.io.FileOutputStream(temporary).use { output ->
                output.write(entries.joinToString("\n").toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) error("rename failed")
        }.onFailure { error -> NPLogger.e("SafStorageBackend", "受保护备份清单写入失败", error) }
            .isSuccess
    }

    companion object {
        private val stores = java.util.concurrent.ConcurrentHashMap<String, SafProtectedBackupStore>()

        fun forContext(context: Context): SafProtectedBackupStore {
            val file = java.io.File(context.applicationContext?.noBackupFilesDir ?: context.noBackupFilesDir, "saf-protected-backups.txt")
            return stores.getOrPut(file.absolutePath) { SafProtectedBackupStore(file) }
        }
    }
}
