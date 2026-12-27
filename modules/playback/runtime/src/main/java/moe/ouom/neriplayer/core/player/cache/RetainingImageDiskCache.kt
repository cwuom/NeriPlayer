@file:OptIn(coil.annotation.ExperimentalCoilApi::class)

package moe.ouom.neriplayer.core.player.cache

import coil.disk.DiskCache
import java.io.File
import java.io.IOException
import java.util.Base64

/** 记录公开 API 使用过的键，让清理时可以找到使用版本化键的封面 */
class RetainingImageDiskCache(
    private val delegate: DiskCache,
    registryFile: File,
    private val fallbackKeys: (String) -> List<String> = { emptyList() }
) : DiskCache by delegate {
    private val registry = ImageCacheKeyRegistry(registryFile)

    @Synchronized
    override fun openSnapshot(key: String): DiskCache.Snapshot? {
        delegate.openSnapshot(key)?.let { snapshot ->
            registry.record(key)
            return snapshot
        }
        for (alias in aliases(key)) {
            val snapshot = delegate.openSnapshot(alias) ?: continue
            registry.record(alias)
            return snapshot
        }
        return snapshotOfAnotherRow(key)
    }

    /** 以前列表里每首歌各存一份封面。没有按 URL 存过的原图离线时只剩那一份，按图片地址找回来 */
    private fun snapshotOfAnotherRow(key: String): DiskCache.Snapshot? {
        if (!key.startsWith(PLAYLIST_ROW_PREFIX)) return null
        val url = embeddedRemoteCoverUrl(key) ?: return null
        return (listOf(url) + fallbackKeys(url)).distinct().asSequence()
            .flatMap(registry::rowsShowing)
            .firstNotNullOfOrNull(delegate::openSnapshot)
    }

    @Synchronized
    override fun openEditor(key: String): DiskCache.Editor? =
        delegate.openEditor(key)?.also { registry.record(key) }

    @Deprecated("Renamed to openSnapshot", ReplaceWith("openSnapshot(key)"))
    override fun get(key: String): DiskCache.Snapshot? = openSnapshot(key)

    @Deprecated("Renamed to openEditor", ReplaceWith("openEditor(key)"))
    override fun edit(key: String): DiskCache.Editor? = openEditor(key)

    @Synchronized
    override fun remove(key: String): Boolean {
        var removed = false
        for (candidate in removalCandidates(key)) {
            if (delegate.remove(candidate)) {
                registry.remove(candidate)
                removed = true
            }
        }
        return removed
    }

    @Synchronized
    override fun clear() {
        delegate.clear()
        registry.clear()
    }

    internal fun knownKeys(): Set<String> = registry.keys()

    internal fun matchesCover(key: String, url: String): Boolean =
        imageCacheKeyMatchesCover(key, url) || legacyAliases(url).any { imageCacheKeyMatchesCover(key, it) }

    private fun legacyAliases(key: String): List<String> = fallbackKeys(key).filter { it != key }.distinct()

    private fun aliases(key: String): List<String> {
        // 各界面的组合键未命中时回退到内嵌的远程 URL，复用按 URL 落盘的同一份原图
        val embedded = embeddedRemoteCoverUrl(key)?.let { listOf(it) + fallbackKeys(it) }.orEmpty()
        return (fallbackKeys(key) + embedded).filter { it != key }.distinct()
    }

    // 内嵌 URL 的旧地址别名只用于读取：保留集合可能只认旧地址，而清理只按组合键本身判断是否保留
    private fun removalCandidates(key: String): List<String> =
        (listOf(key) + legacyAliases(key) + listOfNotNull(embeddedRemoteCoverUrl(key))).distinct()

    /** 只认这个键自己的条目。清理和估算要知道它还在不在，不能拿到同一张图的别的条目 */
    @Synchronized
    internal fun exactSnapshot(key: String): DiskCache.Snapshot? = delegate.openSnapshot(key)

    internal fun flushKeys() = registry.flush()
}

private val coverVersionSuffix = Regex("[0-9]+\\|[0-9]+\\|[0-9]+")
private val blurStrengthPrefix = Regex("(?:null|[0-9]+\\.[0-9]+(?:E-?[0-9]+)?):.+")
private val remoteCoverUrl = Regex("https?://.+")
private const val SURFACE_DATA_MARKER = "|data="
private const val PLAYLIST_ROW_PREFIX = "playlist-row-cover|"
private val urlFirstKeyPrefixes = listOf("nowplaying-cover|" to "|", "nowplaying-blur:" to ":")

/**
 * imageCacheKeyMatchesCover 的反向规则：只取出 http(s) 地址，本地路径和 content 来源从不回退到 URL 条目。
 * URL 自身可以含分隔符，键能按多种方式切出合法地址时无法确定原图，宁可未命中也不回退到别的图片。
 */
internal fun embeddedRemoteCoverUrl(key: String): String? = embeddedUrlCandidates(key)
    .filter { url -> url != key && remoteCoverUrl.matches(url) && imageCacheKeyMatchesCover(key, url) }
    .distinct()
    .singleOrNull()

/** 组合键未命中时，[RetainingImageDiskCache] 能否回退到 [url] 自己的条目 */
fun imageCacheKeyFallsBackToUrl(key: String, url: String): Boolean = embeddedRemoteCoverUrl(key) == url

private fun embeddedUrlCandidates(key: String): Sequence<String> = sequence {
    // 封面和模糊背景键的 URL 后面还有字段，每个切点都要试
    urlFirstKeyPrefixes.filter { (prefix, _) -> key.startsWith(prefix) }.forEach { (prefix, separator) ->
        occurrences(key, separator, prefix.length).forEach { end -> yield(key.substring(prefix.length, end)) }
    }
    // 列表行键前面的身份字段本身含 |，URL 固定追加在最后一段
    if (key.startsWith(PLAYLIST_ROW_PREFIX)) yield(key.substringAfterLast('|'))
    occurrences(key, SURFACE_DATA_MARKER, 0).forEach { marker ->
        yield(key.substring(marker + SURFACE_DATA_MARKER.length))
    }
}

private fun occurrences(key: String, separator: String, from: Int): Sequence<Int> =
    generateSequence(key.indexOf(separator, from).takeIf { it >= 0 }) { previous ->
        key.indexOf(separator, previous + 1).takeIf { it >= 0 }
    }

internal fun imageCacheKeyMatchesCover(key: String, url: String): Boolean {
    if (key == url) return true
    if (key.endsWith("|data=$url") && key.length > "|data=$url".length) return true
    if (key.startsWith("playlist-row-cover|") && key.endsWith("|$url")) return true
    val coverPrefix = "nowplaying-cover|$url|"
    if (key.startsWith(coverPrefix)) {
        val suffix = key.removePrefix(coverPrefix).removeSuffix("|data=$url")
        return coverVersionSuffix.matches(suffix)
    }
    val blurPrefix = "nowplaying-blur:$url:"
    return key.startsWith(blurPrefix) && blurStrengthPrefix.matches(key.removePrefix(blurPrefix))
}

private class ImageCacheKeyRegistry(private val file: File) {
    private val knownKeys = linkedSetOf<String>()
    private var knownCharacters = 0
    private var appendedLines = 0
    private var dirty = false

    init {
        try {
            if (file.isFile && file.length() <= MAX_REGISTRY_BYTES) {
                file.useLines { lines ->
                    lines.take(MAX_LOG_LINES).forEach { line ->
                        appendedLines++
                        try {
                            remember(String(Base64.getDecoder().decode(line), Charsets.UTF_8))
                        } catch (_: IllegalArgumentException) {
                            // 单行损坏不影响 Coil 本身读取已有缓存
                        }
                    }
                }
            }
        } catch (_: IOException) {
            // 注册表是兼容索引，读取失败时仍允许 Coil 正常工作
        } catch (_: SecurityException) {
            // 缓存目录不可读时，保持图片加载原有的错误处理
        }
    }

    @Synchronized
    fun keys(): Set<String> = knownKeys.toSet()

    @Synchronized
    fun rowsShowing(url: String): List<String> = knownKeys.filter { key ->
        key.startsWith(PLAYLIST_ROW_PREFIX) && key.endsWith("|$url") && embeddedRemoteCoverUrl(key) == url
    }

    @Synchronized
    fun record(key: String) {
        if (!remember(key)) return
        val encoded = encode(key) + "\n"
        val fileSize = try {
            file.length()
        } catch (_: SecurityException) {
            dirty = true
            return
        }
        if (appendedLines >= MAX_LOG_LINES || fileSize + encoded.length > MAX_REGISTRY_BYTES) {
            dirty = true
            flush()
        } else {
            if (!updateFile {
                    file.parentFile?.mkdirs()
                    file.appendText(encoded)
                }) dirty = true
            appendedLines++
        }
    }

    @Synchronized
    fun remove(key: String) {
        if (knownKeys.remove(key)) {
            knownCharacters -= key.length
            dirty = true
        }
    }

    @Synchronized
    fun clear() {
        knownKeys.clear()
        knownCharacters = 0
        dirty = true
        flush()
    }

    @Synchronized
    fun flush() {
        if (!dirty) return
        if (updateFile {
                file.parentFile?.mkdirs()
                val temporary = File(file.parentFile, "${file.name}.tmp")
                try {
                    temporary.bufferedWriter().use { writer ->
                        knownKeys.forEach { key -> writer.append(encode(key)).append('\n') }
                    }
                    if (!temporary.renameTo(file)) throw IOException("Cannot update image cache key registry")
                } finally {
                    temporary.delete()
                }
            }) {
            dirty = false
            appendedLines = knownKeys.size
        }
    }

    private fun remember(key: String): Boolean {
        if (key.length > MAX_KEY_CHARACTERS || !knownKeys.add(key)) return false
        knownCharacters += key.length
        while (knownKeys.size > MAX_KEYS || knownCharacters > MAX_KNOWN_CHARACTERS) {
            val iterator = knownKeys.iterator()
            knownCharacters -= iterator.next().length
            iterator.remove()
            dirty = true
        }
        return true
    }

    private fun encode(key: String): String = Base64.getEncoder().encodeToString(key.toByteArray(Charsets.UTF_8))

    private inline fun updateFile(update: () -> Unit): Boolean = try {
        update()
        true
    } catch (_: IOException) {
        // 索引写入失败后，未追踪的条目会在保留清理时保守留下
        false
    } catch (_: SecurityException) {
        // 注册表不改变 Coil 在只读缓存目录上的行为
        false
    }

    private companion object {
        const val MAX_KEYS = 8192
        const val MAX_KEY_CHARACTERS = 4096
        const val MAX_KNOWN_CHARACTERS = 512 * 1024
        const val MAX_LOG_LINES = MAX_KEYS * 2
        const val MAX_REGISTRY_BYTES = 4L * 1024 * 1024
    }
}
