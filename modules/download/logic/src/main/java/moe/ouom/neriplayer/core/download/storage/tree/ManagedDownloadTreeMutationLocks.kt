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

    // 备份名是 "." + 原名 + "." + UUID + ".backup"，比原名多 45 字节，单个文件名上限 255 字节
    private const val CONCURRENT_COMMIT_MAX_NAME_BYTES = 200
    private const val FAT_INVALID_CHARACTERS = "\"*/:<>?\\|"
    private val PROVIDER_NUMBERED_NAME = Regex(""".*\s\(\d+\)(\.[^.]*)?""", RegexOption.DOT_MATCHES_ALL)
    private val COMBINING_MARKS = Regex("""\p{M}+""")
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

    /**
     * SAF 写入提交用的锁：能证明系统不会改写最终文件名时才只锁文件名，否则独占整个目录
     *
     * Provider 会把非法字符换成下划线、截断超长名字、给重名文件追加 " (1)"，
     * 这时实际落盘的名字和请求的不同，另一个按实际名字提交的写入可能被本次回滚删掉
     * 需要列目录对账备份的写入（目标是否存在未知）也必须独占目录
     */
    fun <T> withCommitLock(
        baseUri: Uri,
        displayName: String,
        targetStateKnown: Boolean,
        block: () -> T
    ): T = withCommitKeyLock(keyFor(baseUri), displayName, targetStateKnown, block)

    internal fun <T> withCommitKeyLock(
        folderKey: String,
        displayName: String,
        targetStateKnown: Boolean,
        block: () -> T
    ): T {
        return if (targetStateKnown && isConcurrentCommitSafeName(displayName)) {
            withEntryKeyLock(folderKey, displayName, block)
        } else {
            withFolderKeyLock(folderKey, block)
        }
    }

    internal fun isConcurrentCommitSafeName(displayName: String): Boolean {
        if (displayName.isEmpty() || displayName != displayName.trim()) return false
        if (displayName.startsWith('.') || displayName.endsWith('.')) return false
        if (displayName.toByteArray(Charsets.UTF_8).size > CONCURRENT_COMMIT_MAX_NAME_BYTES) return false
        if (displayName.any(::isProviderRewrittenChar)) return false
        return !PROVIDER_NUMBERED_NAME.matches(displayName)
    }

    /**
     * Unicode Default_Ignorable_Code_Point 的 BMP 部分（DerivedCoreProperties.txt）
     * Android 内核的 NFDICF 比较会直接丢掉这些字符，"song\u115F.flac" 和 "song.flac" 是同一个文件；
     * BMP 以外的那几段由代理字符检查拦下
     */
    private val DEFAULT_IGNORABLE_RANGES = listOf(
        0x00AD..0x00AD, 0x034F..0x034F, 0x061C..0x061C, 0x115F..0x1160, 0x17B4..0x17B5,
        0x180B..0x180F, 0x200B..0x200F, 0x202A..0x202E, 0x2060..0x206F, 0x3164..0x3164,
        0xFE00..0xFE0F, 0xFEFF..0xFEFF, 0xFFA0..0xFFA0, 0xFFF0..0xFFF8
    )

    internal fun isDefaultIgnorable(character: Char): Boolean {
        return DEFAULT_IGNORABLE_RANGES.any { character.code in it }
    }

    private fun isProviderRewrittenChar(character: Char): Boolean {
        return character in FAT_INVALID_CHARACTERS || Character.isSurrogate(character) || isDefaultIgnorable(character) ||
            when (Character.getType(character).toByte()) {
                Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR,
                Character.PARAGRAPH_SEPARATOR, Character.UNASSIGNED, Character.PRIVATE_USE -> true
                else -> false
            }
    }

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

    /**
     * 文件名锁的键宁可把不同名字并到一起，也不能让文件系统认为相同的两个名字落到不同的锁
     * 兼容分解、两轮大写后小写、最后去掉组合符号，覆盖大小写折叠（ẞ/ß/SS、K/K、ᾳ/αι）和 NFC/NFD 写法
     * 测试用 Python casefold + NFD（与 f2fs casefold 相同）生成的全表核对
     */
    internal fun entryName(displayName: String): String {
        var folded = Normalizer.normalize(displayName.filterNot(::isDefaultIgnorable), Normalizer.Form.NFKD)
        // 先做大小写映射再去组合符号：ᾳ 的下标 iota 大写后才变成 Ι；两轮覆盖 ẞ → ß → ss 这种两步映射
        repeat(2) {
            folded = Normalizer.normalize(
                folded.uppercase(Locale.ROOT).lowercase(Locale.ROOT),
                Normalizer.Form.NFKD
            )
        }
        return COMBINING_MARKS.replace(folded, "")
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
