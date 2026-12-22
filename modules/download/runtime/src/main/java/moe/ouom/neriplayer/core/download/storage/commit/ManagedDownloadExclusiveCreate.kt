package moe.ouom.neriplayer.core.download.storage.commit

import java.io.File
import java.io.IOException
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
 * 否则它会一直占着正式名字，等着写入的元数据永远写不进来。挪之前先把去向记进标记，中途被杀时下次接着处理。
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

/** 调用方已持有 [target] 的锁（锁不可重入） */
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
    val setAside = SetAsideRecord.parse(firstLine)
    if (setAside != null) {
        val aside = readAttributesOrMissing(setAside.file(target).toPath()) ?: return false
        if (aside !== MISSING_ATTRIBUTES) return settleSetAsideFile(target, setAside, expected)
    }
    if (targetAttributes === MISSING_ATTRIBUTES || '\n' !in markerText) {
        deleteMarkerQuietly(markerPath)
        return false
    }
    // 记了去向而那里没有文件：还没挪就被杀，或者已经放回原名，都按没记身份处理
    val recordedKey = if (setAside == null) firstLine else ""
    if (recordedKey.isEmpty() && expected.isNotEmpty() && targetAttributes.isRegularFile && targetAttributes.size() == 0L) {
        return setAsideUnclaimedEmptyFile(target, expected)
    }
    val sameFile = targetAttributes.isRegularFile &&
        recordedKey.isNotEmpty() &&
        targetAttributes.fileKey()?.toString() == recordedKey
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

/**
 * 归属不明的空文件挪到哪去了。[placeholderKey] 只在放回内容时才有：那时先独占创建一个空文件占住原名，
 * 记下它的身份，重启后凭它认出原名下的空文件是自己占的
 */
internal data class SetAsideRecord(val token: String, val placeholderKey: String = "") {
    fun file(target: File): File = shortTemporaryFile(target, "$token.unclaimed")

    fun firstLine(): String = "$PREFIX$token $placeholderKey".trim()

    companion object {
        private const val PREFIX = "unclaimed "
        private val TOKEN = Regex("[0-9a-f-]{36}")

        fun parse(firstLine: String): SetAsideRecord? {
            if (!firstLine.startsWith(PREFIX)) return null
            val fields = firstLine.removePrefix(PREFIX).split(' ', limit = 2)
            return SetAsideRecord(fields[0], fields.getOrElse(1) { "" }).takeIf { TOKEN.matches(it.token) }
        }
    }
}

/** 把归属不明的空文件改名成同目录的隐藏文件，不删。没挪成时标记留着，下次再试 */
private fun setAsideUnclaimedEmptyFile(target: File, expected: ByteArray): Boolean {
    val record = SetAsideRecord(java.util.UUID.randomUUID().toString())
    return try {
        writeDurably(exclusiveCreateMarker(target), exclusiveCreateMarkerText(record.firstLine(), expected))
        java.nio.file.Files.move(target.toPath(), record.file(target).toPath())
        settleSetAsideFile(target, record, expected)
    } catch (_: Exception) {
        false
    }
}

/**
 * 处理已经挪开的文件：还是空的就到此为止；查到是空的之后、改名之前别的应用刚好写入了内容，就放回原名。
 * 原名已经被别的文件占着时不替换，内容留在隐藏文件里。没处理完时标记留着，下次接着来
 */
private fun settleSetAsideFile(target: File, record: SetAsideRecord, expected: ByteArray): Boolean {
    val aside = record.file(target)
    val markerPath = exclusiveCreateMarker(target).toPath()
    return try {
        val empty = java.nio.file.Files.size(aside.toPath()) == 0L
        if (!empty && !putBackWithoutReplacing(target, aside, record, expected)) {
            NPLogger.w("NERI-Download", "原名已被占用，挪开的内容保留在 ${aside.name}: ${target.name}")
        }
        deleteMarkerQuietly(markerPath)
        empty && readAttributesOrMissing(target.toPath()) === MISSING_ATTRIBUTES
    } catch (_: Exception) {
        false
    }
}

/**
 * 这种存储没有硬链接，而改名会替换已有文件：先独占创建一个空文件占住原名，再用挪开的文件替换它，
 * 换掉的只会是自己刚建、仍为空的文件。原名被别的文件占着时返回 false。
 * 用改名而不是复制：别的应用可能还开着这个文件在写，改名不会让它写丢
 */
private fun putBackWithoutReplacing(target: File, aside: File, record: SetAsideRecord, expected: ByteArray): Boolean {
    var placeholderKey = record.placeholderKey
    if (!isEmptyFileWithKey(target, placeholderKey)) {
        try {
            java.nio.file.Files.createFile(target.toPath())
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            return false
        }
        placeholderKey = exclusiveCreateFileKey(target)
        writeDurably(
            exclusiveCreateMarker(target),
            exclusiveCreateMarkerText(record.copy(placeholderKey = placeholderKey).firstLine(), expected)
        )
        if (!isEmptyFileWithKey(target, placeholderKey)) return false
    }
    java.nio.file.Files.move(
        aside.toPath(),
        target.toPath(),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        java.nio.file.StandardCopyOption.ATOMIC_MOVE
    )
    return true
}

private fun isEmptyFileWithKey(file: File, key: String): Boolean {
    if (key.isEmpty()) return false
    val attributes = readAttributesOrMissing(file.toPath()) ?: throw IOException("查询文件属性失败: ${file.name}")
    return attributes.isRegularFile && attributes.size() == 0L && attributes.fileKey()?.toString() == key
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
