package moe.ouom.neriplayer.core.download.storage.commit

import java.io.File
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

/** 标记第一行是独占创建出的文件身份（还没记下时为空），其余是这次要写入的完整内容 */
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
 * 否则它会一直占着正式名字，等着写入的元数据永远写不进来。
 * 其余情况一律不动那个文件，只删掉过期的标记。名字因此空出来时返回 true
 */
internal fun recoverInterruptedExclusiveCreate(target: File): Boolean {
    val markerPath = exclusiveCreateMarker(target).toPath()
    val targetPath = target.toPath()
    // 只把明确的"不存在"当作不存在；其余查询或读取失败一律保留标记和文件，下次再判断
    val markerAttributes = readAttributesOrMissing(markerPath) ?: return false
    if (markerAttributes === MISSING_ATTRIBUTES || !markerAttributes.isRegularFile) return false
    val targetAttributes = readAttributesOrMissing(targetPath) ?: return false
    if (targetAttributes === MISSING_ATTRIBUTES) {
        deleteMarkerQuietly(markerPath)
        return false
    }
    val markerText = runCatching { String(java.nio.file.Files.readAllBytes(markerPath), Charsets.UTF_8) }
        .getOrNull() ?: return false
    val newline = markerText.indexOf('\n')
    if (newline < 0) {
        deleteMarkerQuietly(markerPath)
        return false
    }
    val recordedKey = markerText.substring(0, newline).trim()
    val expected = markerText.substring(newline + 1).toByteArray(Charsets.UTF_8)
    if (recordedKey.isEmpty() && expected.isNotEmpty() && targetAttributes.isRegularFile && targetAttributes.size() == 0L) {
        // 没挪成时标记留着，下次再试
        if (!setAsideUnclaimedEmptyFile(target)) return false
        deleteMarkerQuietly(markerPath)
        return true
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
 * 把归属不明的空文件改名成同目录的隐藏文件，不删。查到是空的之后、改名之前别的应用可能刚好写入了内容，
 * 那就把它放回原名（原名又被占时留在新名字下，内容仍在）
 */
private fun setAsideUnclaimedEmptyFile(target: File): Boolean {
    val aside = shortTemporaryFile(target, "${java.util.UUID.randomUUID()}.unclaimed").toPath()
    return try {
        java.nio.file.Files.move(target.toPath(), aside)
        if (java.nio.file.Files.size(aside) == 0L) {
            true
        } else {
            java.nio.file.Files.move(aside, target.toPath())
            false
        }
    } catch (_: Exception) {
        false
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
