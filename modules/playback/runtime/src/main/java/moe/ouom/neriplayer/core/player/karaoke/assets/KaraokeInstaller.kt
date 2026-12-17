package moe.ouom.neriplayer.core.player.karaoke.assets

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeNpuSpec
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** 模型和运行库固定发布在这个 release 下，应用不经过 GitHub API，直接取文件 */
internal const val KARAOKE_RELEASE_BASE_URL =
    "https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v2/"
internal const val KARAOKE_MANIFEST_NAME = "nvs-manifest.json"

private const val MAX_IMPORT_BYTES = 512L * 1024 * 1024
private const val MAX_MANIFEST_BYTES = 512L * 1024
private const val STORAGE_MARGIN_BYTES = 32L * 1024 * 1024
private const val COPY_BUFFER_BYTES = 1 shl 16
private val ZipMagic = byteArrayOf('P'.code.toByte(), 'K'.code.toByte())

/** 用户手动选中的一个文件 */
internal class KaraokeImportSource(val open: () -> InputStream?)

internal class KaraokeImportSummary(val manifest: Boolean, val runtime: Boolean, val models: Int) {
    val anything: Boolean get() = manifest || runtime || models > 0
}

/**
 * 取清单、下载并安装运行库和模型
 * abi 为 null 表示这台设备没有可用的运行库，npuArchitecture 为 null 表示用不了 NPU
 */
internal class KaraokeInstaller(
    private val store: KaraokeAssetStore,
    private val downloader: KaraokeDownloader,
    private val abi: String?,
    private val npuArchitecture: String? = null,
    private val baseUrl: String = KARAOKE_RELEASE_BASE_URL
) {
    fun cachedManifest(): KaraokeManifest? = store.readManifest()?.let(::usableManifest)

    /** @throws KaraokeInstallException 取不到或看不懂清单 */
    suspend fun refreshManifest(): KaraokeManifest {
        val fetched = parseOrThrow(downloader.fetchText(baseUrl + KARAOKE_MANIFEST_NAME))
        return withContext(Dispatchers.IO) {
            try {
                storeManifest(fetched)
            } catch (error: IOException) {
                throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
            }
        }
    }

    private fun storeManifest(fetched: KaraokeManifest): KaraokeManifest =
        withInstalledModels(fetched).also { store.writeManifest(it.toJson()) }

    private fun withInstalledModels(fetched: KaraokeManifest): KaraokeManifest =
        cachedManifest().let { previous ->
            // NPU 权重可能先于运行库导入，只要权重还在就记着它
            fetched.keepingNpu(previous, store::isInstalled)
                .keepingInstalled(previous) { store.isInstalled(it.file) }
        }

    fun isInstalled(model: KaraokeManifestModel): Boolean =
        abi != null && store.isRuntimeInstalled(abi) && store.isInstalled(model.file)

    val supportsNpu: Boolean get() = npuArchitecture != null

    /** 这台设备能用这个模型的 NPU 版，不论是否已经下载 */
    fun offersNpu(model: KaraokeManifestModel): Boolean = supportsNpu && model.npu != null

    /** 能用 NPU 计算；发布页换了权重而新的还没下载时，用旧的那份 */
    fun isNpuInstalled(model: KaraokeManifestModel): Boolean {
        val weights = model.installedNpu(store::isInstalled) ?: return false
        return npuArchitecture != null && store.isNpuRuntimeInstalled(npuArchitecture) && store.isInstalled(weights.file)
    }

    /** onNpu 只应在 [isNpuInstalled] 时传入 true */
    fun specOf(model: KaraokeManifestModel, onNpu: Boolean = false): KaraokeModelSpec? {
        val targetAbi = abi ?: return null
        return KaraokeModelSpec(
            id = model.id,
            file = store.modelFile(model.file),
            layout = model.layout,
            runtimeDirectory = store.runtimeDirectory(targetAbi),
            memoryMb = model.memoryMb,
            npu = if (onNpu) npuSpecOf(model) else null
        )
    }

    private fun npuSpecOf(model: KaraokeManifestModel): KaraokeNpuSpec? {
        val weights = model.installedNpu(store::isInstalled) ?: return null
        val architecture = npuArchitecture ?: return null
        return KaraokeNpuSpec(store.modelFile(weights.file), store.npuDirectory(architecture), architecture, weights.memoryMb)
    }

    fun delete(manifest: KaraokeManifest, model: KaraokeManifestModel) = deleteFiles(manifest, listOf(model))

    /**
     * 删掉这些模型的文件；清单里别的模型也用到的文件，只要那个模型还装着就留下
     * 模型装没装看它自己的 CPU 文件，NPU 权重离开它用不了
     */
    private fun deleteFiles(manifest: KaraokeManifest, removed: List<KaraokeManifestModel>) =
        deleteUnused(manifest, removed.map { it.id }.toSet(), removed.flatMap(::filesOf))

    private fun deleteUnused(manifest: KaraokeManifest, ownerIds: Set<String>, files: List<KaraokeRemoteFile>) {
        val inUse = manifest.models.filter { it.id !in ownerIds && store.isInstalled(it.file) }
            .flatMap(::filesOf).map(store::modelFile).toSet()
        files.filter { store.modelFile(it) !in inUse }.forEach(store::deleteModel)
    }

    private fun filesOf(model: KaraokeManifestModel): List<KaraokeRemoteFile> =
        listOfNotNull(model.file, model.npu?.file, model.previousNpu?.file)

    /** 装好这个模型还要下载多少字节，已经下载了一部分的文件只算剩下的 */
    fun pendingBytes(manifest: KaraokeManifest, model: KaraokeManifestModel): Long {
        val runtime = abi?.takeUnless(store::isRuntimeInstalled)?.let { manifest.runtimePackages[it] }
        val weights = model.file.takeUnless(store::isInstalled)
        return listOfNotNull(runtime, weights).sumOf(store::missingBytes)
    }

    /** 装好这个模型的 NPU 版还要下载多少字节；发布页上没有时为 0 */
    fun pendingNpuBytes(manifest: KaraokeManifest, model: KaraokeManifestModel): Long {
        val architecture = npuArchitecture ?: return 0L
        val runtime = manifest.npuPackages[architecture].takeUnless { store.isNpuRuntimeInstalled(architecture) }
        val weights = model.npu?.file?.takeUnless(store::isInstalled)
        return listOfNotNull(runtime, weights).sumOf(store::missingBytes)
    }

    /** @throws KaraokeInstallException */
    suspend fun install(
        manifest: KaraokeManifest,
        model: KaraokeManifestModel,
        onProgress: (KaraokeDownloadStage, Long, Long) -> Unit
    ) = guardStorage { installMissing(manifest, model, onProgress) }

    /** @throws KaraokeInstallException */
    suspend fun installNpu(
        manifest: KaraokeManifest,
        model: KaraokeManifestModel,
        onProgress: (KaraokeDownloadStage, Long, Long) -> Unit
    ) = guardStorage {
        val architecture = npuArchitecture ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        val weights = model.npu ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        requireSpace(pendingNpuBytes(manifest, model))
        if (!store.isNpuRuntimeInstalled(architecture)) {
            installArchive(manifest.npuPackages[architecture], onProgress) { store.installNpuRuntime(it, architecture) }
        }
        if (!store.isInstalled(weights.file)) installWeights(weights.file, onProgress)
        // 新权重装好了，被它换掉的旧权重没有别的模型在用就删掉
        model.previousNpu?.let { deleteUnused(manifest, setOf(model.id), listOf(it.file)) }
    }

    private suspend fun guardStorage(block: suspend () -> Unit) = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (error: IOException) {
            throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
        }
    }

    private suspend fun installMissing(
        manifest: KaraokeManifest,
        model: KaraokeManifestModel,
        onProgress: (KaraokeDownloadStage, Long, Long) -> Unit
    ) {
        val targetAbi = abi ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        requireSpace(pendingBytes(manifest, model))
        if (!store.isRuntimeInstalled(targetAbi)) {
            installArchive(manifest.runtimePackages[targetAbi], onProgress) { store.installRuntime(it, targetAbi) }
        }
        if (!store.isInstalled(model.file)) installWeights(model.file, onProgress)
        // 新版已经可用，同一档位的旧版不再需要
        deleteFiles(manifest, manifest.models.filter { it.tier == model.tier && it.id != model.id })
    }

    private fun requireSpace(bytes: Long) {
        if (store.usableBytes < bytes + STORAGE_MARGIN_BYTES) throw KaraokeInstallException(KaraokeInstallFailure.STORAGE)
    }

    private suspend fun installArchive(
        archive: KaraokeRemoteFile?,
        onProgress: (KaraokeDownloadStage, Long, Long) -> Unit,
        unpack: (File) -> Boolean
    ) {
        if (archive == null) throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        val part = store.partFile(archive)
        downloader.download(baseUrl + archive.name, archive, part) {
            onProgress(KaraokeDownloadStage.RUNTIME, it, archive.sizeBytes)
        }
        val installed = unpack(part)
        part.delete()
        if (!installed) throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
    }

    private suspend fun installWeights(file: KaraokeRemoteFile, onProgress: (KaraokeDownloadStage, Long, Long) -> Unit) {
        val part = store.partFile(file)
        downloader.download(baseUrl + file.name, file, part) { onProgress(KaraokeDownloadStage.MODEL, it, file.sizeBytes) }
        store.installModel(part, file)
    }

    /**
     * 从用户选中的文件安装：清单、运行库压缩包、模型可以一次选多个，顺序不限
     * @throws KaraokeInstallException 没有任何一个文件能用
     */
    suspend fun importFiles(sources: List<KaraokeImportSource>): KaraokeImportSummary = withContext(Dispatchers.IO) {
        val copies = try {
            sources.mapIndexedNotNull { index, source ->
                coroutineContext.ensureActive()
                copyImport(source, store.newImportFile(index))
            }
        } catch (error: IOException) {
            store.clearImports()
            throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
        }
        try {
            val summary = installImports(copies)
            if (!summary.anything) throw KaraokeInstallException(KaraokeInstallFailure.UNRECOGNIZED_FILE)
            summary
        } catch (error: IOException) {
            throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
        } finally {
            copies.forEach { it.file.delete() }
        }
    }

    private class ImportedFile(val file: File, val sha256: String, val zip: Boolean)

    private fun installImports(copies: List<ImportedFile>): KaraokeImportSummary {
        // 先找清单，模型要对照清单里的校验值才能确认身份
        val imported = copies.asSequence()
            .filter { !it.zip && it.file.length() <= MAX_MANIFEST_BYTES }
            .firstNotNullOfOrNull { usableManifest(it.file.readText()) }
        val manifest = imported?.let(::withInstalledModels) ?: cachedManifest()
        var runtime = false
        var models = 0
        copies.forEach { copy ->
            val weights = manifest?.models.orEmpty().flatMap(::filesOf).firstOrNull { it.sha256 == copy.sha256 }
            when {
                weights != null -> {
                    store.installModel(copy.file, weights)
                    models++
                }
                copy.zip && installAnyRuntime(copy.file) -> runtime = true
            }
        }
        // 清单最后写：中途失败时仍然沿用原来的清单和模型
        if (imported != null && manifest != null) store.writeManifest(manifest.toJson())
        return KaraokeImportSummary(imported != null, runtime, models)
    }

    private fun installAnyRuntime(archive: File): Boolean =
        (abi != null && store.installRuntime(archive, abi)) ||
            (npuArchitecture != null && store.installNpuRuntime(archive, npuArchitecture))

    private fun copyImport(source: KaraokeImportSource, target: File): ImportedFile? {
        val input = source.open() ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        var head = ByteArray(0)
        input.use {
            target.outputStream().use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (total == 0L) head = buffer.copyOf(minOf(read, ZipMagic.size))
                    total += read
                    if (total > MAX_IMPORT_BYTES) {
                        target.delete()
                        return null
                    }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        return ImportedFile(target, sha256, head.contentEquals(ZipMagic))
    }

    private fun usableManifest(text: String): KaraokeManifest? =
        (parseKaraokeManifest(text, KaraokeRuntimeCatalog.RUNTIME_ID) as? KaraokeManifestResult.Usable)?.manifest

    private fun parseOrThrow(text: String): KaraokeManifest =
        when (val result = parseKaraokeManifest(text, KaraokeRuntimeCatalog.RUNTIME_ID)) {
            is KaraokeManifestResult.Usable -> result.manifest
            KaraokeManifestResult.NeedsNewerApp -> throw KaraokeInstallException(KaraokeInstallFailure.APP_TOO_OLD)
            KaraokeManifestResult.Invalid -> throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
        }
}
