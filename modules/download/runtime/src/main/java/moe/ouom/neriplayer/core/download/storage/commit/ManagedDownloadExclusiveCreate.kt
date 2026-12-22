package moe.ouom.neriplayer.core.download.storage.commit

import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.backend.FileStorageMutationLocks
import moe.ouom.neriplayer.core.download.storage.migration.copy.sha256MigrationContent

internal fun exclusiveCreateMarker(target: File): File =
    shortTemporaryFile(target, "npcreate")

/** 同目录的隐藏文件，名字只用目标名的摘要：目标名本身就可能接近 255 字节的上限，再加后缀会写不了 */
internal fun shortTemporaryFile(target: File, suffix: String): File {
    val digest = sha256MigrationContent(target.name.byteInputStream()).take(SHORT_TEMPORARY_DIGEST_LENGTH)
    return File(target.parentFile, ".np-$digest.$suffix")
}

private const val SHORT_TEMPORARY_DIGEST_LENGTH = 32

internal fun exclusiveCreateFileKey(target: File): String =
    java.nio.file.Files.readAttributes(
        target.toPath(),
        java.nio.file.attribute.BasicFileAttributes::class.java,
        java.nio.file.LinkOption.NOFOLLOW_LINKS
    ).fileKey()?.toString().orEmpty()

/**
 * 标记第一行是独占创建出的文件身份（还没记下时为空；空文件正在挪开时是 [SetAsideRecord]），
 * 其余是这次要写入的完整内容
 */
internal fun exclusiveCreateMarkerText(fileKey: String, encoded: ByteArray): String =
    fileKey + "\n" + encoded.toString(Charsets.UTF_8)

/** 先写同目录临时文件并落盘，再原子替换：被杀时旧标记或新标记总有一份完整的 */
internal fun writeDurably(file: File, text: String) {
    val temporary = File(file.parentFile, file.name + ".tmp")
    java.io.FileOutputStream(temporary).use { output ->
        output.write(text.toByteArray(Charsets.UTF_8))
        output.flush()
        output.fd.sync()
    }
    java.nio.file.Files.move(
        temporary.toPath(),
        file.toPath(),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        java.nio.file.StandardCopyOption.ATOMIC_MOVE
    )
}

/**
 * 不支持硬链接时的独占创建写到一半被杀，正式名字下可能留着自己的半截文件。只有同时满足才删：
 * - 标记里记下的文件身份和它一致；
 * - 它的内容是这次要写入内容的真前缀（写完整的文件保留）。
 * 刚创建、还没来得及记身份就被杀时，名字下是一个空文件，证明不了是谁的：不删，改名挪到一边，
 * 否则它会一直占着正式名字，等着写入的元数据永远写不进来。挪之前先把去向记进标记，中途被杀时下次接着处理
 * （[settleSetAsideFiles]）。
 * 其余情况一律不动那个文件，只删掉过期的标记。名字因此空出来时返回 true
 */
internal fun recoverInterruptedExclusiveCreate(target: File): Boolean {
    if (readAttributesOrMissing(exclusiveCreateMarker(target).toPath()) === MISSING_ATTRIBUTES) return false
    // 应用内的其他写入都要拿这把锁：查看、挪开、放回之间不会有它们插进来。等不到锁就留给下次
    return try {
        FileStorageMutationLocks.withTargetLockBlocking(target) { recoverInterruptedExclusiveCreateLocked(target) }
    } catch (_: Exception) {
        false
    }
}

/** 调用方已持有 [target] 的锁（锁不可重入）。读写失败时抛出，标记和文件都留着 */
internal fun recoverInterruptedExclusiveCreateLocked(target: File): Boolean {
    val markerPath = exclusiveCreateMarker(target).toPath()
    val targetPath = target.toPath()
    // 只把明确的"不存在"当作不存在；其余查询或读取失败一律保留标记和文件，下次再判断
    val markerAttributes = readAttributesOrMissing(markerPath) ?: return false
    if (markerAttributes === MISSING_ATTRIBUTES || !markerAttributes.isRegularFile) return false
    val targetAttributes = readAttributesOrMissing(targetPath) ?: return false
    val markerText = runCatching { String(java.nio.file.Files.readAllBytes(markerPath), Charsets.UTF_8) }
        .getOrNull() ?: return false
    val firstLine = markerText.substringBefore('\n').trim()
    val expected = markerText.substringAfter('\n', "").toByteArray(Charsets.UTF_8)
    SetAsideRecord.parse(firstLine)?.let { record -> return settleSetAsideFiles(target, record, expected) }
    if (targetAttributes === MISSING_ATTRIBUTES || '\n' !in markerText) {
        deleteMarkerQuietly(markerPath)
        return false
    }
    if (firstLine.isEmpty() && expected.isNotEmpty() && targetAttributes.isRegularFile && targetAttributes.size() == 0L) {
        return setAsideAndSettle(target, targetAttributes, SetAsideRecord(emptyList()), expected)
    }
    val sameFile = targetAttributes.isRegularFile &&
        firstLine.isNotEmpty() &&
        targetAttributes.fileKey()?.toString() == firstLine
    val actual = if (sameFile && targetAttributes.size() < expected.size) {
        runCatching { java.nio.file.Files.readAllBytes(targetPath) }.getOrNull() ?: return false
    } else {
        null
    }
    val partialOfOurs = actual != null &&
        actual.size < expected.size &&
        actual.indices.all { index -> actual[index] == expected[index] }
    if (!partialOfOurs) {
        deleteMarkerQuietly(markerPath)
        return false
    }
    try {
        java.nio.file.Files.delete(targetPath)
    } catch (_: java.nio.file.NoSuchFileException) {
        // 已经没了，同样算清理完成
    } catch (_: Exception) {
        return false
    }
    deleteMarkerQuietly(markerPath)
    return true
}

/** 正式名字下归属不明的文件先后挪到哪去了：每挪一次，改名之前先加一个 */
internal data class SetAsideRecord(val tokens: List<String>) {
    fun files(target: File): List<File> = tokens.map { token -> shortTemporaryFile(target, "$token.unclaimed") }

    fun firstLine(): String = PREFIX + tokens.joinToString(" ")

    companion object {
        private const val PREFIX = "unclaimed "
        private val TOKEN = Regex("[0-9a-f-]{36}")

        fun parse(firstLine: String): SetAsideRecord? =
            firstLine.takeIf { it.startsWith(PREFIX) }
                ?.removePrefix(PREFIX)
                ?.split(' ')
                ?.takeIf { tokens -> tokens.all(TOKEN::matches) }
                ?.let(::SetAsideRecord)
    }
}

/** 刚被动过的文件可能还有应用开着在写，先不挪，标记留到下次 */
internal const val SET_ASIDE_QUIET_MS = 30_000L

/** 把正式名字下的文件改名成同目录的隐藏文件（名字是随机的，不会盖掉别的文件），不删，再看有没有内容要放回 */
private fun setAsideAndSettle(
    target: File,
    targetAttributes: java.nio.file.attribute.BasicFileAttributes,
    record: SetAsideRecord,
    expected: ByteArray
): Boolean {
    val idleMs = System.currentTimeMillis() - targetAttributes.lastModifiedTime().toMillis()
    if (kotlin.math.abs(idleMs) < SET_ASIDE_QUIET_MS) return false
    val next = SetAsideRecord(record.tokens + java.util.UUID.randomUUID().toString())
    writeDurably(exclusiveCreateMarker(target), exclusiveCreateMarkerText(next.firstLine(), expected))
    java.nio.file.Files.move(target.toPath(), next.files(target).last().toPath())
    return settleSetAsideFiles(target, next, expected)
}

/**
 * 挪开的文件都是空的就到此为止；查到是空的之后、改名之前别的应用刚好写入了内容，就把内容复制回原名。
 * - 只在原名空着时独占创建，任何时候都不替换已有文件，挪开的文件也不删；
 * - 原名下是空文件或这份内容的一部分：可能是上次还没挪或放回到一半就被杀，再挪开一次重来；
 * - 原名下是别的内容：不动它，要放回的内容留在隐藏文件里。
 * 读写失败时抛出，标记留着，下次接着来
 */
private fun settleSetAsideFiles(target: File, record: SetAsideRecord, expected: ByteArray): Boolean {
    // 只跳过明确不存在的；查询失败的照样去读，读不了就抛出
    val contents = record.files(target)
        .filter { file -> readAttributesOrMissing(file.toPath()) !== MISSING_ATTRIBUTES }
        .map(File::readBytes)
    val content = contents.fold(ByteArray(0)) { kept, next -> if (kept.startsWith(next)) kept else next }
    val targetAttributes = readAttributesOrMissing(target.toPath()) ?: return false
    if (targetAttributes === MISSING_ATTRIBUTES) {
        if (content.isNotEmpty()) writeOnlyIfAbsent(target, content)
    } else {
        val current = if (targetAttributes.isRegularFile && targetAttributes.size() <= content.size) target.readBytes() else null
        val unfinished = current != null && content.startsWith(current) &&
            (content.isEmpty() || current.size < content.size)
        if (unfinished) return setAsideAndSettle(target, targetAttributes, record, expected)
        if (content.isNotEmpty() && !content.contentEquals(current)) {
            NPLogger.w("NERI-Download", "原名已被占用，挪开的内容保留在同目录的 .unclaimed 文件: ${target.name}")
        }
    }
    deleteMarkerQuietly(exclusiveCreateMarker(target).toPath())
    return targetAttributes === MISSING_ATTRIBUTES && contents.isNotEmpty() && content.isEmpty()
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    prefix.size <= size && prefix.indices.all { index -> this[index] == prefix[index] }

private fun writeOnlyIfAbsent(target: File, content: ByteArray) {
    java.nio.channels.FileChannel.open(
        target.toPath(),
        java.nio.file.StandardOpenOption.CREATE_NEW,
        java.nio.file.StandardOpenOption.WRITE
    ).use { output ->
        val buffer = java.nio.ByteBuffer.wrap(content)
        while (buffer.hasRemaining()) output.write(buffer)
        output.force(true)
    }
}

private val MISSING_ATTRIBUTES: java.nio.file.attribute.BasicFileAttributes =
    object : java.nio.file.attribute.BasicFileAttributes {
        override fun lastModifiedTime() = java.nio.file.attribute.FileTime.fromMillis(0)
        override fun lastAccessTime() = java.nio.file.attribute.FileTime.fromMillis(0)
        override fun creationTime() = java.nio.file.attribute.FileTime.fromMillis(0)
        override fun isRegularFile() = false
        override fun isDirectory() = false
        override fun isSymbolicLink() = false
        override fun isOther() = false
        override fun size() = 0L
        override fun fileKey(): Any? = null
    }

/** 文件不存在返回 MISSING_ATTRIBUTES；其他查询失败返回 null */
private fun readAttributesOrMissing(path: java.nio.file.Path): java.nio.file.attribute.BasicFileAttributes? =
    try {
        java.nio.file.Files.readAttributes(
            path,
            java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS
        )
    } catch (_: java.nio.file.NoSuchFileException) {
        MISSING_ATTRIBUTES
    } catch (_: Exception) {
        null
    }

private fun deleteMarkerQuietly(path: java.nio.file.Path) {
    runCatching { java.nio.file.Files.deleteIfExists(path) }
}
