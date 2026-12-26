package moe.ouom.neriplayer.core.player.lyrics.align.assets

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.karaoke.assets.ImportCopies
import moe.ouom.neriplayer.core.player.karaoke.assets.ImportedFile
import moe.ouom.neriplayer.core.player.karaoke.assets.KARAOKE_RELEASE_BASE_URL
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRemoteFile
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.withImports
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import java.io.File
import java.io.IOException
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** 模型和读音表固定发布在这个 release 下，应用不经过 GitHub API，直接取文件 */
internal const val LYRIC_ALIGN_RELEASE_BASE_URL =
    "https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/"
internal const val LYRIC_ALIGN_MANIFEST_NAME = "nla-manifest.json"

/** 经第三方代理取到的清单必须和它一致，其余文件再由清单核对；换 release 或改清单时要一起更新 */
internal const val LYRIC_ALIGN_MANIFEST_SHA256 = "965b61f2c929cdd6baac97ab56d12ef76f8e9cdb7626511dea173460210d3d2e"

private const val STORAGE_MARGIN_BYTES = 32L * 1024 * 1024
private const val MAX_MANIFEST_BYTES = 64L * 1024

/** 已经装好、可以直接载入的全部文件 */
internal data class LyricAlignAssets(
    val model: File,
    val pronunciation: File,
    val scores: ScoreLayout,
    val runtimeDirectory: File,
    val abi: String,
    /** 用来核对的另一个模型，没有时只听一遍 */
    val second: File? = null
) {
    /** 换了模型或读音表，以前的对齐结果就要重新算；文件名里带有内容的校验值 */
    val version: String get() = listOfNotNull(model, pronunciation, second).joinToString("|") { it.name }
}

/**
 * 取清单、下载或导入歌词对齐要用的文件
 *
 * 推理运行库和卡拉 OK 是同一份，哪边先装好另一边就不用再下载；[abi] 为 null 表示这台设备没有可用的运行库
 */
internal class LyricAlignInstaller(
    private val files: KaraokeAssetStore,
    private val runtimes: KaraokeAssetStore,
    private val downloader: KaraokeDownloader,
    private val abi: String?,
    private val tier: LyricAlignTier,
    private val baseUrl: String = LYRIC_ALIGN_RELEASE_BASE_URL,
    private val karaokeBaseUrl: String = KARAOKE_RELEASE_BASE_URL,
    private val manifestSha256: String = LYRIC_ALIGN_MANIFEST_SHA256
) {
    val supported: Boolean get() = abi != null

    fun clearLeftoverImports() = files.clearLeftoverImports()

    /** 没有装齐时返回 null */
    fun installed(): LyricAlignAssets? {
        val manifest = storedManifest() ?: return null
        val target = abi?.takeIf(runtimes::isRuntimeInstalled) ?: return null
        if (!wanted(manifest).all(files::isInstalled)) return null
        return LyricAlignAssets(
            model = files.modelFile(manifest.modelFor(tier)),
            pronunciation = files.modelFile(manifest.pronunciation),
            scores = manifest.scores,
            runtimeDirectory = runtimes.runtimeDirectory(target),
            abi = target,
            second = manifest.second?.let(files::modelFile)
        )
    }

    /** @throws KaraokeInstallException */
    suspend fun install(onProgress: (downloaded: Long, total: Long) -> Unit): LyricAlignAssets {
        val text = downloader.fetchText(baseUrl + LYRIC_ALIGN_MANIFEST_NAME, manifestSha256)
        val manifest = parseOrThrow(text)
        return withContext(Dispatchers.IO) {
            try {
                download(manifest, onProgress)
                // 清单最后写：中途失败时原来装好的还能用
                files.writeManifest(text)
                files.keepOnly(wanted(manifest))
                installed() ?: throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
            } catch (error: IOException) {
                throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
            }
        }
    }

    /**
     * 从用户选中的文件安装：一个离线包，或者清单、模型、读音表和运行库一起选上，顺序不限。
     * 不全时认出来的先留着，其余的可以再导入，也可以下载补齐
     * @throws KaraokeInstallException
     */
    suspend fun importFiles(sources: List<KaraokeImportSource>): LyricAlignAssets = withContext(Dispatchers.IO) {
        files.withImports(sources) { picked -> installImports(picked.flatMap { unpack(it) ?: listOf(it) }) }
    }

    /** 离线包就是把发布页上的文件装进一个压缩包；不是离线包时返回 null */
    private fun ImportCopies.unpack(picked: ImportedFile): List<ImportedFile>? {
        if (!picked.zip) return null
        return try {
            ZipFile(picked.file).use { openPack(it) }
        } catch (_: ZipException) {
            null
        }
    }

    /** 只解开这台设备用得上的，其余的不占地方 */
    private fun ImportCopies.openPack(zip: ZipFile): List<ImportedFile>? {
        val entries = zip.entries().asSequence().filterNot { it.isDirectory }.associateBy { it.name.substringAfterLast('/') }
        fun extract(name: String): ImportedFile? = entries[name]?.let { entry -> zip.getInputStream(entry).use { add(it) } }
        val manifest = extract(LYRIC_ALIGN_MANIFEST_NAME) ?: return null
        return listOf(manifest) + neededFrom(manifest).mapNotNull { extract(it) }
    }

    private fun neededFrom(manifest: ImportedFile): List<String> {
        val known = manifestText(manifest)?.let(::usableManifest) ?: return emptyList()
        val runtime = abi?.let { runtimes.runtimeArchives(it, known.runtimePackages) }.orEmpty()
        return (wanted(known) + runtime).map { it.name }
    }

    private fun installImports(picked: List<ImportedFile>): LyricAlignAssets {
        val target = abi ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        val chosen = picked.firstNotNullOfOrNull(::manifestText)
        val text = chosen ?: knownManifest()
        val manifest = parseOrThrow(text)
        val placed = picked.count { place(it, manifest, target) }
        if (chosen == null && placed == 0) throw KaraokeInstallException(KaraokeInstallFailure.UNRECOGNIZED_FILE)
        return finishImport(text, manifest, target)
    }

    /** 模型要对照清单里的校验值才能确认身份；没有一起选清单时，用等着补齐的或者装好的那份 */
    private fun knownManifest(): String =
        listOfNotNull(files.readPendingManifest(), files.readManifest()).firstOrNull { usableManifest(it) != null }
            ?: throw KaraokeInstallException(KaraokeInstallFailure.UNRECOGNIZED_FILE)

    private fun finishImport(text: String, manifest: LyricAlignManifest, target: String): LyricAlignAssets {
        val complete = runtimes.isRuntimeInstalled(target) && wanted(manifest).all(files::isInstalled)
        // 清单决定用哪份模型：新的还没齐、旧的还能用时，不能先换掉
        if (complete || installed() == null) files.writeManifest(text) else files.writePendingManifest(text)
        if (!complete) throw KaraokeInstallException(KaraokeInstallFailure.INCOMPLETE_FILES)
        files.keepOnly(wanted(manifest))
        return installed() ?: throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
    }

    private fun manifestText(picked: ImportedFile): String? {
        if (picked.zip || picked.file.length() > MAX_MANIFEST_BYTES) return null
        return picked.file.readText().takeIf {
            parse(it) != LyricAlignManifestResult.Invalid
        }
    }

    /** 认出来并放好时返回 true */
    private fun place(picked: ImportedFile, manifest: LyricAlignManifest, target: String): Boolean {
        val file = wanted(manifest).firstOrNull { it.sha256 == picked.sha256 }
            ?: return picked.zip && runtimes.installRuntime(picked.file, target)
        if (!files.isInstalled(file)) files.installModel(picked.file, file)
        return true
    }

    /** 运行库可能正被卡拉 OK 使用，不在这里删 */
    fun delete() {
        files.clearPendingManifest()
        files.keepOnly(emptyList())
    }

    private suspend fun download(manifest: LyricAlignManifest, onProgress: (Long, Long) -> Unit) {
        val target = abi ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        val queue = wanted(manifest).filterNot(files::isInstalled)
        checkSpace(listOfNotNull(missingRuntime(manifest, target)) + queue)
        var total = queue.sumOf { it.sizeBytes }
        var finished = 0L
        if (!runtimes.isRuntimeInstalled(target)) {
            val models = total
            runtimes.installFirstRuntime(target, manifest.runtimePackages) { archive ->
                total = models + archive.sizeBytes
                // 清单里没有的运行库只在卡拉 OK 的发布页上
                val source = if (archive in manifest.runtimePackages.values) baseUrl else karaokeBaseUrl
                val part = files.partFile(archive)
                downloader.download(source + archive.name, archive, part) { onProgress(it, total) }
                installRuntime(part, target)
                finished = archive.sizeBytes
            }
        }
        for (file in queue) {
            val part = files.partFile(file)
            downloader.download(baseUrl + file.name, file, part) { onProgress(finished + it, total) }
            files.installModel(part, file)
            finished += file.sizeBytes
        }
    }

    private fun missingRuntime(manifest: LyricAlignManifest, target: String): KaraokeRemoteFile? =
        if (runtimes.isRuntimeInstalled(target)) null else runtimes.runtimeArchives(target, manifest.runtimePackages).firstOrNull()

    private fun checkSpace(queue: List<KaraokeRemoteFile>) {
        if (files.usableBytes < queue.sumOf(files::missingBytes) + STORAGE_MARGIN_BYTES) {
            throw KaraokeInstallException(KaraokeInstallFailure.STORAGE)
        }
    }

    private fun installRuntime(archive: File, target: String) {
        val intact = runtimes.installRuntime(archive, target)
        archive.delete()
        if (!intact) throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
    }

    private fun wanted(manifest: LyricAlignManifest): List<KaraokeRemoteFile> =
        listOfNotNull(manifest.modelFor(tier), manifest.second, manifest.pronunciation)

    private fun storedManifest(): LyricAlignManifest? = files.readManifest()?.let(::usableManifest)

    private fun usableManifest(text: String): LyricAlignManifest? = (parse(text) as? LyricAlignManifestResult.Usable)?.manifest

    private fun parse(text: String): LyricAlignManifestResult = parseLyricAlignManifest(text, KaraokeRuntimeCatalog.RUNTIME_ID)

    private fun parseOrThrow(text: String): LyricAlignManifest =
        when (val result = parse(text)) {
            is LyricAlignManifestResult.Usable -> result.manifest
            LyricAlignManifestResult.NeedsNewerApp -> throw KaraokeInstallException(KaraokeInstallFailure.APP_TOO_OLD)
            LyricAlignManifestResult.Invalid -> throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
        }
}
