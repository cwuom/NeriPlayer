package moe.ouom.neriplayer.core.download.storage.tree

import android.net.Uri
import android.provider.DocumentsContract
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * SAF 目录变更锁
 *
 * withLock 独占整个目录，用于建目录、写 .nomedia、侧载文件这类需要看到稳定目录内容的操作
 * withEntryLock 只独占目录里的一个文件名，同目录不同文件名的提交可以并行；
 * 它同时持有目录的共享锁，所以仍与 withLock 互斥
 *
 * 文件名按 NFC + 小写比较，共享存储不区分大小写，大小写不同的两个名字落到同一个文件上
 */
object ManagedDownloadTreeMutationLocks {
    private const val ENTRY_STRIPE_COUNT = 64
    private val folderLocks = ConcurrentHashMap<String, ReentrantReadWriteLock>()
    private val entryStripes = Array(ENTRY_STRIPE_COUNT) { Any() }

    fun <T> withLock(
        baseUri: Uri,
        parentDocumentId: String? = null,
        block: () -> T
    ): T = withFolderKeyLock(keyFor(baseUri, parentDocumentId), block)

    fun <T> withEntryLock(
        baseUri: Uri,
        displayName: String,
        parentDocumentId: String? = null,
        block: () -> T
    ): T = withEntryKeyLock(keyFor(baseUri, parentDocumentId), displayName, block)

    internal fun <T> withFolderKeyLock(folderKey: String, block: () -> T): T {
        val lock = folderLock(folderKey)
        // 读锁不能升级成写锁，持有同目录文件名锁时再要整目录锁会永久等待
        check(lock.isWriteLockedByCurrentThread || lock.readHoldCount == 0) {
            "持有目录内文件名锁时不能再获取整目录锁: $folderKey"
        }
        lock.writeLock().lock()
        try {
            return block()
        } finally {
            lock.writeLock().unlock()
        }
    }

    internal fun <T> withEntryKeyLock(folderKey: String, displayName: String, block: () -> T): T {
        val folder = folderLock(folderKey)
        folder.readLock().lock()
        try {
            return synchronized(entryStripes[entryStripe(folderKey, displayName)], block)
        } finally {
            folder.readLock().unlock()
        }
    }

    internal fun entryStripe(folderKey: String, displayName: String): Int {
        return Math.floorMod("$folderKey|${entryName(displayName)}".hashCode(), ENTRY_STRIPE_COUNT)
    }

    internal fun entryName(displayName: String): String {
        return Normalizer.normalize(displayName, Normalizer.Form.NFC).lowercase(Locale.ROOT)
    }

    internal fun isFolderWriteLocked(folderKey: String): Boolean = folderLock(folderKey).isWriteLocked

    internal fun folderReadLockCount(folderKey: String): Int = folderLock(folderKey).readLockCount

    private fun folderLock(folderKey: String): ReentrantReadWriteLock {
        return folderLocks.computeIfAbsent(folderKey) { ReentrantReadWriteLock() }
    }

    fun keyFor(baseUri: Uri, parentDocumentId: String? = null): String {
        val treeDocumentId = try {
            DocumentsContract.getTreeDocumentId(baseUri)
        } catch (error: SecurityException) {
            throw error
        } catch (_: Exception) {
            null
        }?.takeIf(String::isNotBlank)
        val documentId = parentDocumentId?.takeIf(String::isNotBlank)
            ?: try {
                DocumentsContract.getDocumentId(baseUri)
            } catch (error: SecurityException) {
                throw error
            } catch (_: Exception) {
                null
            }?.takeIf(String::isNotBlank)
        val scope = treeDocumentId ?: baseUri.toString()
        return "${baseUri.authority.orEmpty()}|$scope|${documentId.orEmpty()}"
    }
}
