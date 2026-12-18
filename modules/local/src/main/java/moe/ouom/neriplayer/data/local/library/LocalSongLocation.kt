package moe.ouom.neriplayer.data.local.library

import android.os.Environment
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags

internal const val DEFAULT_PRIMARY_STORAGE_ROOT = "/storage/emulated/0"

private const val EXTERNAL_STORAGE_DOCUMENTS = "com.android.externalstorage.documents"
private const val DOWNLOADS_DOCUMENTS = "com.android.providers.downloads.documents"
private const val DOCUMENT_SEGMENT = "/document/"
private const val TREE_SEGMENT = "/tree/"

/** 主存储的真实根路径；多用户设备上不是 0，取不到时（单元测试）退回默认值 */
internal val primaryStorageRoot: String by lazy {
    runCatching { Environment.getExternalStorageDirectory()?.absolutePath }
        .getOrNull()
        ?.takeIf { it.startsWith("/") }
        ?.let(::trimDirectoryPath)
        ?: DEFAULT_PRIMARY_STORAGE_ROOT
}

/**
 * 歌曲所在目录的绝对路径
 *
 * 文件路径和 SAF 文档引用自己就带着路径；MediaStore 的 content:// 引用不带，
 * 这时用标签索引里向系统查到的目录
 */
fun localSongDirectory(
    song: SongItem,
    tags: LocalTrackTags? = null,
    primaryRoot: String = primaryStorageRoot
): String? {
    val fromReference = sequenceOf(song.localFilePath, song.explicitLocalSourceReference, song.mediaUri)
        .firstNotNullOfOrNull { reference -> localReferenceFilePath(reference, primaryRoot) }
        ?.let(::parentDirectory)
    return fromReference ?: tags?.directory?.let { normalizeDirectoryPath(it, primaryRoot) }
}

/** 文件名优先用扫描时记录的，其次从引用里取，最后才用歌名，保证排序有稳定依据 */
fun localSongFileName(song: SongItem, primaryRoot: String = primaryStorageRoot): String {
    song.localFileName?.takeIf { it.isNotBlank() }?.let { return it }
    val fromReference = sequenceOf(song.localFilePath, song.mediaUri)
        .firstNotNullOfOrNull { reference -> localReferenceFilePath(reference, primaryRoot) }
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() }
    return fromReference ?: song.displayName()
}

internal fun localReferenceFilePath(reference: String?, primaryRoot: String = primaryStorageRoot): String? {
    val raw = reference?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val path = when {
        raw.startsWith("/") -> raw
        raw.startsWith("file://", ignoreCase = true) -> fileUriPath(raw)
        raw.startsWith("content://", ignoreCase = true) -> documentUriFilePath(raw, primaryRoot)
        else -> null
    } ?: return null
    return normalizeDirectoryPath(path, primaryRoot).takeIf { it.length > 1 }
}

private fun fileUriPath(raw: String): String? {
    val afterScheme = raw.substring("file://".length)
    val pathStart = afterScheme.indexOf('/')
    if (pathStart < 0) return null
    val encoded = afterScheme.substring(pathStart).substringBefore('?').substringBefore('#')
    return percentDecode(encoded).takeIf { it.startsWith("/") }
}

/**
 * SAF 文档引用的 documentId 形如 `primary:Music/Album/01.flac`，卷名加相对路径就是真实位置
 *
 * 其他 Provider 的 documentId 只是一个不透明的编号，推不出路径
 */
private fun documentUriFilePath(raw: String, primaryRoot: String): String? {
    val withoutScheme = raw.substring("content://".length).substringBefore('?').substringBefore('#')
    val authority = withoutScheme.substringBefore('/')
    val documentStart = withoutScheme.lastIndexOf(DOCUMENT_SEGMENT)
    if (documentStart < 0) return null
    val documentId = percentDecode(withoutScheme.substring(documentStart + DOCUMENT_SEGMENT.length))
    return when (authority) {
        EXTERNAL_STORAGE_DOCUMENTS -> externalStorageDocumentPath(documentId, primaryRoot)
        DOWNLOADS_DOCUMENTS -> documentId.removePrefix("raw:").takeIf { it != documentId && it.startsWith("/") }
        else -> null
    }
}

/** 授权文件夹对应的目录，写法和 [localSongDirectory] 一致；云盘这类不在外部存储上的文件夹返回 null */
fun localTreeDirectory(treeUri: String, primaryRoot: String = primaryStorageRoot): String? {
    val withoutScheme = treeUri.substringAfter("content://", missingDelimiterValue = "")
    val treeStart = withoutScheme.indexOf(TREE_SEGMENT)
    if (treeStart < 0 || withoutScheme.substring(0, treeStart) != EXTERNAL_STORAGE_DOCUMENTS) return null
    val documentId = percentDecode(withoutScheme.substring(treeStart + TREE_SEGMENT.length).substringBefore('/'))
    val separator = documentId.indexOf(':')
    if (separator <= 0) return null
    val root = externalStorageVolumeRoot(documentId.substring(0, separator), primaryRoot)
    return normalizeDirectoryPath("$root/${documentId.substring(separator + 1)}", primaryRoot)
}

private fun externalStorageDocumentPath(documentId: String, primaryRoot: String): String? {
    val separator = documentId.indexOf(':')
    if (separator <= 0) return null
    val relative = documentId.substring(separator + 1).trim('/')
    if (relative.isEmpty()) return null
    return "${externalStorageVolumeRoot(documentId.substring(0, separator), primaryRoot)}/$relative"
}

private fun externalStorageVolumeRoot(volume: String, primaryRoot: String): String = when (volume.lowercase()) {
    "primary" -> primaryRoot
    "home" -> "$primaryRoot/Documents"
    else -> "/storage/$volume"
}

enum class LocalStorageVolume { PRIMARY, REMOVABLE }

/** [path] 正好是一个存储卷的根时返回它的类型，界面据此显示“内部存储”“存储卡”而不是一串路径 */
fun localStorageVolumeOf(path: String, primaryRoot: String = primaryStorageRoot): LocalStorageVolume? = when {
    path == primaryRoot || path.matches(EMULATED_VOLUME_ROOT) -> LocalStorageVolume.PRIMARY
    path.matches(REMOVABLE_VOLUME_ROOT) -> LocalStorageVolume.REMOVABLE
    else -> null
}

/** 目录相对所在存储卷的部分，卷根本身返回空串 */
fun localDirectoryPathInVolume(path: String): String =
    path.removePrefix(storageVolumeRoot(path)).trim('/')

fun localDirectoryVolumeRoot(path: String): String = storageVolumeRoot(path)

/** [directory] 就是 [parent]，或者在它下面 */
internal fun isDirectoryInside(directory: String, parent: String): Boolean =
    directory == parent || directory.startsWith("${parent.trimEnd('/')}/")

internal fun parentDirectory(filePath: String): String? {
    val separator = filePath.trimEnd('/').lastIndexOf('/')
    return if (separator <= 0) null else filePath.substring(0, separator)
}

/** 同一个主存储有好几种写法，统一成一种，否则同一个目录会在树里出现两次 */
internal fun normalizeDirectoryPath(path: String, primaryRoot: String = primaryStorageRoot): String {
    val trimmed = trimDirectoryPath(path)
    PRIMARY_STORAGE_ALIASES.forEach { alias ->
        if (trimmed == alias) return primaryRoot
        if (trimmed.startsWith("$alias/")) return primaryRoot + trimmed.substring(alias.length)
    }
    return trimmed
}

private fun trimDirectoryPath(path: String): String {
    val collapsed = path.trim().replace(REPEATED_SLASHES, "/")
    return if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed
}

/** 存储卷根：主存储、SD 卡各算一个卷，其余路径按第一段归类 */
internal fun storageVolumeRoot(directory: String): String {
    val segments = directory.split('/').filter { it.isNotEmpty() }
    return when {
        segments.size >= 3 && segments[0] == "storage" && segments[1] == "emulated" ->
            "/storage/emulated/${segments[2]}"
        segments.size >= 2 && segments[0] == "storage" -> "/storage/${segments[1]}"
        segments.isNotEmpty() -> "/${segments[0]}"
        else -> "/"
    }
}

private fun percentDecode(value: String): String {
    if ('%' !in value) return value
    val result = StringBuilder(value.length)
    // 中文路径的一个字会编码成连续几个 %XX，要攒齐字节再按 UTF-8 还原
    val pendingBytes = java.io.ByteArrayOutputStream()
    var index = 0
    while (index < value.length) {
        val decoded = if (value[index] == '%' && index + 2 < value.length) {
            hexValue(value[index + 1], value[index + 2])
        } else {
            null
        }
        if (decoded != null) {
            pendingBytes.write(decoded)
            index += 3
            continue
        }
        if (pendingBytes.size() > 0) {
            result.append(String(pendingBytes.toByteArray(), Charsets.UTF_8))
            pendingBytes.reset()
        }
        result.append(value[index])
        index += 1
    }
    if (pendingBytes.size() > 0) result.append(String(pendingBytes.toByteArray(), Charsets.UTF_8))
    return result.toString()
}

private fun hexValue(high: Char, low: Char): Int? {
    val highValue = Character.digit(high, 16)
    val lowValue = Character.digit(low, 16)
    return if (highValue < 0 || lowValue < 0) null else highValue * 16 + lowValue
}

private val REPEATED_SLASHES = Regex("/{2,}")
private val EMULATED_VOLUME_ROOT = Regex("/storage/emulated/\\d+")
private val REMOVABLE_VOLUME_ROOT = Regex("/storage/(?!emulated$)[^/]+")

private val PRIMARY_STORAGE_ALIASES = listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary")

/** 按人读文件名的习惯排序：数字段按数值比较，`2.mp3` 排在 `10.mp3` 前面 */
object NaturalNameOrder : Comparator<String> {
    override fun compare(left: String, right: String): Int {
        var leftIndex = 0
        var rightIndex = 0
        while (leftIndex < left.length && rightIndex < right.length) {
            val leftChar = left[leftIndex]
            val rightChar = right[rightIndex]
            if (leftChar.isDigit() && rightChar.isDigit()) {
                val leftEnd = digitRunEnd(left, leftIndex)
                val rightEnd = digitRunEnd(right, rightIndex)
                val compared = compareDigitRuns(left, leftIndex, leftEnd, right, rightIndex, rightEnd)
                if (compared != 0) return compared
                leftIndex = leftEnd
                rightIndex = rightEnd
            } else {
                val compared = leftChar.lowercaseChar().compareTo(rightChar.lowercaseChar())
                if (compared != 0) return compared
                leftIndex++
                rightIndex++
            }
        }
        val remaining = (left.length - leftIndex).compareTo(right.length - rightIndex)
        return if (remaining != 0) remaining else left.compareTo(right)
    }

    private fun digitRunEnd(text: String, start: Int): Int {
        var end = start
        while (end < text.length && text[end].isDigit()) end++
        return end
    }

    private fun compareDigitRuns(
        left: String,
        leftStart: Int,
        leftEnd: Int,
        right: String,
        rightStart: Int,
        rightEnd: Int
    ): Int {
        var leftSignificant = leftStart
        while (leftSignificant < leftEnd - 1 && left[leftSignificant] == '0') leftSignificant++
        var rightSignificant = rightStart
        while (rightSignificant < rightEnd - 1 && right[rightSignificant] == '0') rightSignificant++
        val lengthCompared = (leftEnd - leftSignificant).compareTo(rightEnd - rightSignificant)
        if (lengthCompared != 0) return lengthCompared
        for (offset in 0 until leftEnd - leftSignificant) {
            val compared = left[leftSignificant + offset].compareTo(right[rightSignificant + offset])
            if (compared != 0) return compared
        }
        return 0
    }
}
