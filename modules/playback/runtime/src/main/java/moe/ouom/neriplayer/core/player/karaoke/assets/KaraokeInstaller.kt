package moe.ouom.neriplayer.core.player.karaoke.assets

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.karaoke.KaraokeAcceleratorFiles
import moe.ouom.neriplayer.core.player.karaoke.KaraokeAcceleratorSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeInstalledFiles
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import java.io.File
import java.io.IOException

/** 模型和运行库固定发布在这个 release 下，应用不经过 GitHub API，直接取文件 */
internal const val KARAOKE_RELEASE_BASE_URL =
    "https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v5/"
internal const val KARAOKE_MANIFEST_NAME = "nvs-manifest.json"

/** 经第三方代理取到的清单必须和它一致，其余文件再由清单核对；换 release 或改清单时要一起更新 */
internal const val KARAOKE_MANIFEST_SHA256 = "ac02c4be44dc2464d482d89de1d0475d1f842a97e401c384e51927833b0b1394"

private const val MAX_MANIFEST_BYTES = 512L * 1024
private const val STORAGE_MARGIN_BYTES = 32L * 1024 * 1024

internal class KaraokeImportSummary(val manifest: Boolean, val runtime: Boolean, val models: Int) {
    val anything: Boolean get() = manifest || runtime || models > 0
}

/**
 * 取清单、下载并安装运行库和模型
 * abi 为 null 表示这台设备没有可用的运行库；accelerators 是这台设备能用的加速处理器，为空时只能用 CPU
 */
internal class KaraokeInstaller(
    private val store: KaraokeAssetStore,
    private val downloader: KaraokeDownloader,
    private val abi: String?,
    accelerators: List<KaraokeAcceleratorRuntime> = emptyList(),
    private val baseUrl: String = KARAOKE_RELEASE_BASE_URL,
    private val manifestSha256: String = KARAOKE_MANIFEST_SHA256
) {
    private val accelerators = accelerators.associateBy { it.accelerator }

    /** 连同以前发布、可能还装着的那些 */
    private val runtimes = accelerators.flatMap { it.versions }

    /** 这台设备能用哪些加速处理器，不论是否已经下载 */
    val supportedAccelerators: Set<KaraokeAccelerator> get() = accelerators.keys

    /** 自动档会不会用这个加速处理器 */
    fun usesAutomatically(accelerator: KaraokeAccelerator): Boolean = accelerators[accelerator]?.automatic == true

    /** 上次核对没通过，不会再用，除非用户要求再试一次 */
    fun isRejected(accelerator: KaraokeAccelerator): Boolean = accelerators[accelerator]?.versions.orEmpty().any(store::isRejected)

    /** 用户要求再试一次：以前核对没通过的记录不算数 */
    fun forgetRejection(accelerator: KaraokeAccelerator) {
        accelerators[accelerator]?.versions.orEmpty().forEach(store::forgetRejection)
    }

    fun cachedManifest(): KaraokeManifest? = store.readManifest()?.let(::usableManifest)

    /** 启动时清掉上次没做完的：导入到一半的文件，编译到一半的网络 */
    fun clearLeftovers() {
        store.clearLeftoverImports()
        runtimes.forEach(store::deleteUnfinishedNetworks)
    }

    /** @throws KaraokeInstallException 取不到或看不懂清单 */
    suspend fun refreshManifest(): KaraokeManifest {
        val fetched = parseOrThrow(downloader.fetchText(baseUrl + KARAOKE_MANIFEST_NAME, manifestSha256))
        return withContext(Dispatchers.IO) {
            try {
                storeManifest(fetched)
            } catch (error: IOException) {
                throw KaraokeInstallException(KaraokeInstallFailure.STORAGE, error)
            }
        }
    }

    private fun storeManifest(fetched: KaraokeManifest): KaraokeManifest =
        withInstalledModels(fetched).also(::saveManifest)

    private fun saveManifest(manifest: KaraokeManifest) {
        store.writeManifest(manifest.toJson())
        // 应用自带地址的运行库包不在清单里，没下载完时同样要留着续传
        val archives = abi?.let { store.catalog.archivesFor(it, manifest.runtimePackages) }.orEmpty()
        val weights = manifest.models.flatMap(::filesOf).filterNot(store::isInstalled)
        val extra = accelerators.values.filterNot(store::isAcceleratorInstalled).mapNotNull { it.archive }
        store.deleteUnreferenced(weights + archives + extra + manifest.runtimePackages.values + manifest.npuPackages.values, runtimesInUse())
    }

    private fun runtimesInUse(): List<KaraokeAcceleratorRuntime> =
        accelerators.values.flatMap { if (store.isAcceleratorInstalled(it)) listOf(it) else it.versions }

    private fun withInstalledModels(fetched: KaraokeManifest): KaraokeManifest =
        cachedManifest().let { previous ->
            // NPU 权重可能先于运行库导入，只要权重还在就记着它
            val known = fetched.keepingNpu(previous, store::isInstalled)
            val listed = known.models.mapNotNull { it.npu?.file }.toSet()
            known.keepingInstalled(previous) { old ->
                // 只装了 NPU 版的旧模型也要留着；新清单还在用同一份权重时，新的那条已经能用，不必再留
                store.isInstalled(old.file) || old.installedNpu(store::isInstalled)?.let { it.file !in listed } == true
            }
        }

    fun isInstalled(model: KaraokeManifestModel): Boolean =
        abi != null && store.isRuntimeInstalled(abi) && store.isInstalled(model.file)

    /** 这台设备能用 [accelerator] 算这个模型，不论是否已经下载；GPU 用的也是 NPU 版的权重 */
    fun offers(accelerator: KaraokeAccelerator, model: KaraokeManifestModel): Boolean =
        accelerator in accelerators && model.npu != null

    /** 能下载到 [accelerator] 要用的文件；没有这种芯片的运行库时，除非已经装好，否则下载了权重也用不了 */
    fun canInstall(accelerator: KaraokeAccelerator, manifest: KaraokeManifest, model: KaraokeManifestModel): Boolean {
        val runtime = accelerators[accelerator] ?: return false
        return model.npu != null && (manifest.archiveOf(runtime) != null || installedRuntime(accelerator, model) != null)
    }

    /** 已经装好、会算这个模型的运行库，新的优先 */
    private fun installedRuntime(accelerator: KaraokeAccelerator, model: KaraokeManifestModel): KaraokeAcceleratorRuntime? =
        accelerators[accelerator]?.versions.orEmpty().firstOrNull { it.computes(model.tier) && store.isAcceleratorInstalled(it) }

    // 和 CPU 的运行库一样，装着的能用就不催着换，反正要下载权重时再一起换成新的；清单里没有新的可下时，旧的接着用
    private fun KaraokeManifest.needsRuntime(runtime: KaraokeAcceleratorRuntime, model: KaraokeManifestModel, weights: KaraokeRemoteFile): Boolean =
        if (store.isInstalled(weights) || archiveOf(runtime) == null) installedRuntime(runtime.accelerator, model) == null
        else !store.isAcceleratorInstalled(runtime)

    private fun KaraokeManifest.archiveOf(runtime: KaraokeAcceleratorRuntime): KaraokeRemoteFile? =
        runtime.archive ?: npuPackages[runtime.variant]

    /** 能用 [accelerator] 计算；发布页换了权重而新的还没下载时，用旧的那份 */
    fun isInstalled(accelerator: KaraokeAccelerator, model: KaraokeManifestModel): Boolean =
        model.installedNpu(store::isInstalled) != null && installedRuntime(accelerator, model) != null

    /** [accelerator] 只应在它已经能用时传入，为 null 时用 CPU */
    fun specOf(model: KaraokeManifestModel, accelerator: KaraokeAccelerator? = null): KaraokeModelSpec? {
        val targetAbi = abi ?: return null
        return KaraokeModelSpec(
            id = model.id,
            file = store.modelFile(model.file),
            layout = model.layout,
            runtimeDirectory = store.runtimeDirectory(targetAbi),
            memoryMb = model.memoryMb,
            accelerated = accelerator?.let { acceleratedSpecOf(model, it) }
        )
    }

    private fun acceleratedSpecOf(model: KaraokeManifestModel, accelerator: KaraokeAccelerator): KaraokeAcceleratorSpec? {
        val weights = model.installedNpu(store::isInstalled) ?: return null
        val runtime = installedRuntime(accelerator, model) ?: accelerators[accelerator] ?: return null
        return KaraokeAcceleratorSpec(
            store.modelFile(weights.file), store.acceleratorDirectory(runtime), runtime, weights.memoryMb, store.networksDirectory(runtime, weights.file)
        )
    }

    /**
     * 界面上每个档位只有一行，所以连同档位里还没换掉的旧版一起删
     * 和别的档位共用的文件，只在那个档位装了自己的 CPU 版时留下；两边都只靠这一份时一起删，否则哪个都删不掉
     */
    fun delete(manifest: KaraokeManifest, model: KaraokeManifestModel) {
        val removed = manifest.models.filter { it.tier == model.tier }
        deleteUnused(manifest, removed, removed.flatMap(::filesOf)) { store.isInstalled(it.file) }
    }

    /**
     * 新版已经可用，同一档位的旧版不再需要；新版沿用的文件要留下
     * 新版只装了 NPU 版时，旧的 CPU 版也留着：NPU 出错时还能接着离线使用，等新的 CPU 版装好再删
     */
    private fun deleteOlder(manifest: KaraokeManifest, model: KaraokeManifestModel) {
        val older = manifest.models.filter { it.tier == model.tier && it.id != model.id }
        val fallback = if (store.isInstalled(model.file)) emptyList() else older.map { it.file }.filter(store::isInstalled)
        deleteUnused(manifest, older, older.flatMap(::filesOf) - (filesOf(model) + fallback).toSet())
    }

    /** 删掉 owners 的这些文件；清单里别的模型也用到的，只要那个模型还在用就留下，默认装着任意一版就算 */
    private fun deleteUnused(
        manifest: KaraokeManifest,
        owners: List<KaraokeManifestModel>,
        files: List<KaraokeRemoteFile>,
        stillUsed: (KaraokeManifestModel) -> Boolean = { filesOf(it).any(store::isInstalled) }
    ) {
        val inUse = (manifest.models - owners.toSet()).filter(stillUsed).flatMap(::filesOf).map(store::modelFile).toSet()
        files.filter { store.modelFile(it) !in inUse }.forEach(store::deleteModel)
        deleteUnusedNetworks(manifest)
    }

    /** 权重删掉、换过或者系统更新以后，以前编译出来的网络没有用了；删除时可能正在编译，所以编译完和启动时也要看一遍 */
    fun deleteUnusedNetworks(manifest: KaraokeManifest) {
        val weights = acceleratedWeights(manifest.models)
        runtimes.forEach { store.deleteNetworksExcept(it, weights) }
    }

    private fun filesOf(model: KaraokeManifestModel): List<KaraokeRemoteFile> =
        listOfNotNull(model.file, model.npu?.file, model.previousNpu?.file)

    /** 装好这个模型还要下载多少字节，已经下载了一部分的文件只算剩下的 */
    fun pendingBytes(manifest: KaraokeManifest, model: KaraokeManifestModel): Long {
        val runtime = abi?.takeIf { needsRuntime(it, model) }?.let {
            store.runtimeArchives(it, manifest.runtimePackages).firstOrNull()
        }
        val weights = model.file.takeUnless(store::isInstalled)
        return listOfNotNull(runtime, weights).sumOf(store::missingBytes)
    }

    // 装着的运行库能用就不催着换；反正要下载模型时，再一起换成最适合这台设备的
    private fun needsRuntime(abi: String, model: KaraokeManifestModel): Boolean =
        if (store.isInstalled(model.file)) !store.isRuntimeInstalled(abi) else !store.isBestRuntimeInstalled(abi)

    /** 读一遍磁盘：每个模型装了哪些版本、每个档位占多少空间，以及 target 的每个版本各差多少字节 */
    fun installedFiles(manifest: KaraokeManifest, target: KaraokeManifestModel?) = KaraokeInstalledFiles(
        cpuIds = manifest.idsOf(::isInstalled),
        accelerators = accelerators.keys.associateWith { acceleratorFiles(it, manifest, target) },
        tierBytes = manifest.models.groupBy { it.tier }.mapValues { (_, versions) -> installedBytes(versions) },
        cpuPendingBytes = target?.let { pendingBytes(manifest, it) } ?: 0L
    )

    private fun acceleratorFiles(accelerator: KaraokeAccelerator, manifest: KaraokeManifest, target: KaraokeManifestModel?) =
        KaraokeAcceleratorFiles(
            installedIds = manifest.idsOf { isInstalled(accelerator, it) },
            availableIds = manifest.idsOf { canInstall(accelerator, manifest, it) },
            pendingBytes = target?.let { pendingBytes(accelerator, manifest, it) } ?: 0L
        )

    // 新旧版本共用的文件只算一次
    private fun installedBytes(versions: List<KaraokeManifestModel>): Long =
        versions.flatMap(::filesOf).distinct().filter(store::isInstalled).sumOf { it.sizeBytes } +
            acceleratedWeights(versions).sumOf { file -> runtimes.sumOf { store.networkBytes(it, file) } }

    private fun acceleratedWeights(models: List<KaraokeManifestModel>): List<KaraokeRemoteFile> =
        models.flatMap { listOfNotNull(it.npu?.file, it.previousNpu?.file) }.distinct().filter(store::isInstalled)

    private fun KaraokeManifest.idsOf(matches: (KaraokeManifestModel) -> Boolean): Set<String> =
        models.filter(matches).map { it.id }.toSet()

    /** 用 [accelerator] 算这个模型还要下载多少字节；发布页上没有时为 0 */
    fun pendingBytes(accelerator: KaraokeAccelerator, manifest: KaraokeManifest, model: KaraokeManifestModel): Long {
        val runtime = accelerators[accelerator] ?: return 0L
        val weights = model.npu?.file ?: return 0L
        val archive = manifest.archiveOf(runtime).takeIf { manifest.needsRuntime(runtime, model, weights) }
        return listOfNotNull(archive, weights.takeUnless(store::isInstalled)).sumOf(store::missingBytes)
    }

    /** @throws KaraokeInstallException */
    suspend fun install(
        manifest: KaraokeManifest,
        model: KaraokeManifestModel,
        onProgress: (KaraokeDownloadStage, Long, Long) -> Unit
    ) = guardStorage { installMissing(manifest, model, onProgress) }

    /** @throws KaraokeInstallException */
    suspend fun installFor(
        accelerator: KaraokeAccelerator,
        manifest: KaraokeManifest,
        model: KaraokeManifestModel,
        onProgress: (KaraokeDownloadStage, Long, Long) -> Unit
    ) = guardStorage {
        val runtime = accelerators[accelerator] ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        val weights = model.npu ?: throw KaraokeInstallException(KaraokeInstallFailure.NOT_PUBLISHED)
        val replacing = manifest.needsRuntime(runtime, model, weights.file)
        val compiled = runtime.setup?.takeIf { replacing || !store.isCompiled(runtime, weights.file) }?.storageBytes(weights.file.sizeBytes) ?: 0L
        requireSpace(pendingBytes(accelerator, manifest, model) + compiled)
        if (replacing) {
            installArchive(manifest.archiveOf(runtime), onProgress) { store.installAccelerator(it, runtime) }
        }
        if (!store.isInstalled(weights.file)) installWeights(weights.file, onProgress)
        // 新权重装好了，被它换掉的旧权重没有别的模型在用就删掉
        model.previousNpu?.let { deleteUnused(manifest, listOf(model), listOf(it.file)) }
        deleteOlder(manifest, model)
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
        if (needsRuntime(targetAbi, model)) {
            store.installFirstRuntime(targetAbi, manifest.runtimePackages) { archive ->
                installArchive(archive, onProgress) { store.installRuntime(it, targetAbi) }
            }
            // 运行库已经能用，没下载完的那些不会再续传
            store.catalog.archivesFor(targetAbi, manifest.runtimePackages).forEach { store.partFile(it).delete() }
        }
        if (!store.isInstalled(model.file)) installWeights(model.file, onProgress)
        deleteOlder(manifest, model)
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
        store.withImports(sources) { copies ->
            installImports(copies).also {
                if (!it.anything) throw KaraokeInstallException(KaraokeInstallFailure.UNRECOGNIZED_FILE)
            }
        }
    }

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
        if (imported != null && manifest != null) saveManifest(manifest)
        return KaraokeImportSummary(imported != null, runtime, models)
    }

    private fun installAnyRuntime(archive: File): Boolean =
        (abi != null && store.installRuntime(archive, abi)) ||
            runtimes.any { store.installAccelerator(archive, it) }

    private fun usableManifest(text: String): KaraokeManifest? =
        (parseKaraokeManifest(text, KaraokeRuntimeCatalog.RUNTIME_ID) as? KaraokeManifestResult.Usable)?.manifest

    private fun parseOrThrow(text: String): KaraokeManifest =
        when (val result = parseKaraokeManifest(text, KaraokeRuntimeCatalog.RUNTIME_ID)) {
            is KaraokeManifestResult.Usable -> result.manifest
            KaraokeManifestResult.NeedsNewerApp -> throw KaraokeInstallException(KaraokeInstallFailure.APP_TOO_OLD)
            KaraokeManifestResult.Invalid -> throw KaraokeInstallException(KaraokeInstallFailure.CORRUPTED)
        }
}
