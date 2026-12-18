package moe.ouom.neriplayer.core.player.lyrics.align.assets

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRemoteFile
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import java.io.File
import java.io.IOException

/** 模型和读音表固定发布在这个 release 下，应用不经过 GitHub API，直接取文件 */
internal const val LYRIC_ALIGN_RELEASE_BASE_URL =
    "https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v1/"
internal const val LYRIC_ALIGN_MANIFEST_NAME = "nla-manifest.json"

private const val STORAGE_MARGIN_BYTES = 32L * 1024 * 1024

/** 已经装好、可以直接载入的全部文件 */
internal data class LyricAlignAssets(
    val model: File,
    val pronunciation: File,
    val symbols: Int,
    val runtimeDirectory: File,
    val abi: String
) {
    /** 换了模型或读音表，以前的对齐结果就要重新算；文件名里带有内容的校验值 */
    val version: String get() = "${model.name}|${pronunciation.name}"
}

/**
 * 取清单、下载并安装歌词对齐要用的文件
 *
 * 推理运行库和卡拉 OK 是同一份，哪边先装好另一边就不用再下载；[abi] 为 null 表示这台设备没有可用的运行库
 */
internal class LyricAlignInstaller(
    private val files: KaraokeAssetStore,
    private val runtimes: KaraokeAssetStore,
    private val downloader: KaraokeDownloader,
    private val abi: String?,
    private val tier: LyricAlignTier,
    private val baseUrl: String = LYRIC_ALIGN_RELEASE_BASE_URL
) {
    val supported: Boolean get() = abi != null

    /** 没有装齐时返回 null */
    fun installed(): LyricAlignAssets? {
        val manifest = storedManifest() ?: return null
        val target = abi?.takeIf(runtimes::isRuntimeInstalled) ?: return null
        if (!wanted(manifest).all(files::isInstalled)) return null
        return LyricAlignAssets(
            model = files.modelFile(manifest.modelFor(tier)),
            pronunciation = files.modelFile(manifest.pronunciation),
            symbols = manifest.symbols,
            runtimeDirectory = runtimes.runtimeDirectory(target),
            abi = target
        )
    }

    /** @throws KaraokeInstallException */
    suspend fun install(onProgress: (downloaded: Long, total: Long) -> Unit): LyricAlignAssets {
        val text = downloader.fetchText(baseUrl + LYRIC_ALIGN_MANIFEST_NAME)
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

    /** 运行库可能正被卡拉 OK 使用，不在这里删 */
    fun delete() = files.keepOnly(emptyList())

    private suspend fun download(manifest: LyricAlignManifest, onProgress: (Long, Long) -> Unit) {
        val target = abi ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        val runtime = missingRuntime(manifest, target)
        val queue = listOfNotNull(runtime) + wanted(manifest).filterNot(files::isInstalled)
        checkSpace(queue)
        val total = queue.sumOf { it.sizeBytes }
        var finished = 0L
        for (file in queue) {
            val part = files.partFile(file)
            downloader.download(baseUrl + file.name, file, part) { onProgress(finished + it, total) }
            if (file === runtime) installRuntime(part, target) else files.installModel(part, file)
            finished += file.sizeBytes
        }
    }

    private fun missingRuntime(manifest: LyricAlignManifest, target: String): KaraokeRemoteFile? =
        if (runtimes.isRuntimeInstalled(target)) {
            null
        } else {
            manifest.runtimePackages[target] ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        }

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
        listOf(manifest.modelFor(tier), manifest.pronunciation)

    private fun storedManifest(): LyricAlignManifest? = files.readManifest()?.let {
        (parseLyricAlignManifest(it, KaraokeRuntimeCatalog.RUNTIME_ID) as? LyricAlignManifestResult.Usable)?.manifest
    }

    private fun parseOrThrow(text: String): LyricAlignManifest =
        when (val result = parseLyricAlignManifest(text, KaraokeRuntimeCatalog.RUNTIME_ID)) {
            is LyricAlignManifestResult.Usable -> result.manifest
            LyricAlignManifestResult.NeedsNewerApp -> throw KaraokeInstallException(KaraokeInstallFailure.APP_TOO_OLD)
            LyricAlignManifestResult.Invalid -> throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
        }
}
