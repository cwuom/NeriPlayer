package moe.ouom.neriplayer.core.player.karaoke.assets

import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 应用能读懂的清单版本；更高的版本需要更新应用 */
internal const val KARAOKE_MANIFEST_SCHEMA = 1

private val FileNamePattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")
private val Sha256Pattern = Regex("[0-9a-f]{64}")
private const val MAX_REUSED_ID_CHARS = 83
private const val MAX_MODEL_BYTES = 512L * 1024 * 1024
private const val MAX_RUNTIME_BYTES = 128L * 1024 * 1024
private const val MAX_MODEL_MEMORY_MB = 8_192

/** 发布页上的一个文件 */
internal data class KaraokeRemoteFile(val name: String, val sizeBytes: Long, val sha256: String)

/** 同一个模型的 NPU 版权重 */
internal data class KaraokeNpuWeights(val file: KaraokeRemoteFile, val memoryMb: Int = 0)

internal data class KaraokeManifestModel(
    val id: String,
    val tier: KaraokeModelTier,
    val file: KaraokeRemoteFile,
    val layout: KaraokeStftLayout,
    val gigaMacsPerSecond: Float,
    /** 运行时额外占用的内存，0 表示清单里没有写 */
    val memoryMb: Int = 0,
    /** 没有 NPU 版时为空 */
    val npu: KaraokeNpuWeights? = null,
    /** 发布页换了 NPU 权重时，已经装好的旧权重；新的装好之前接着用它 */
    val previousNpu: KaraokeNpuWeights? = null
) {
    /** 能直接用的 NPU 权重，新的优先 */
    fun installedNpu(isInstalled: (KaraokeRemoteFile) -> Boolean): KaraokeNpuWeights? =
        listOfNotNull(npu, previousNpu).firstOrNull { isInstalled(it.file) }
}

/**
 * 发布页上的清单：说明有哪些模型、各自的大小和校验值，以及运行库压缩包
 * 清单本身不被信任为代码来源，运行库是否可用只看应用内置的哈希
 */
internal data class KaraokeManifest(
    val runtimeId: String,
    val runtimePackages: Map<String, KaraokeRemoteFile>,
    val models: List<KaraokeManifestModel>,
    /** 按 NPU 架构区分的运行库；清单是给别的版本准备的时候为空，只影响 NPU，不影响 CPU */
    val npuPackages: Map<String, KaraokeRemoteFile> = emptyMap()
) {
    fun model(id: String): KaraokeManifestModel? = models.firstOrNull { it.id == id }

    /** 优先用指定的模型，其次是推荐档位，再其次是清单里的第一个 */
    fun choose(preferredId: String, recommended: KaraokeModelTier): KaraokeManifestModel? =
        (model(preferredId) ?: models.firstOrNull { it.tier == recommended } ?: models.firstOrNull())
            ?.let(::latestOf)

    /** 每个档位排在最前面的是最新版；旧版只在新版装好之前继续使用，不出现在界面上 */
    val latestModels: List<KaraokeManifestModel> get() = models.distinctBy { it.tier }

    fun latestOf(model: KaraokeManifestModel): KaraokeManifestModel = models.first { it.tier == model.tier }

    /**
     * 换上新清单时，把已经装好、但新清单里不再列出的模型文件留在后面，用户不必先重新下载才能继续用
     * 新清单可能沿用原来的 id 换了文件，这时旧的那份改用带校验值的 id，两者才能并存
     */
    fun keepingInstalled(previous: KaraokeManifest?, isInstalled: (KaraokeManifestModel) -> Boolean): KaraokeManifest {
        val files = models.map { it.file }.toSet()
        val ids = models.map { it.id }.toSet()
        val kept = previous?.models.orEmpty()
            .filter { it.file !in files && isInstalled(it) }
            .map { if (it.id in ids) it.copy(id = "${it.id.take(MAX_REUSED_ID_CHARS)}-${it.file.sha256.take(12)}") else it }
        return if (kept.isEmpty()) this else copy(models = models + kept)
    }

    /**
     * 已经装好的 NPU 版换上新清单后照样能用：新清单没提到 NPU 版时继续记着它，
     * 提到的是另一份权重时把它记为旧权重，新的装好之前接着用
     */
    fun keepingNpu(previous: KaraokeManifest?, isInstalled: (KaraokeRemoteFile) -> Boolean): KaraokeManifest {
        val known = previous?.models.orEmpty().mapNotNull { old -> old.installedNpu(isInstalled)?.let { old.file to it } }.toMap()
        return copy(models = models.map { it.withInstalledNpu(known[it.file], isInstalled) })
    }

    /**
     * 一份 NPU 权重只归最先列出它的档位
     * 两个档位共用一份时，只装了 NPU 版的那个会被另一个连带删掉，留着又哪个都删不掉
     */
    fun withOwnNpuWeights(): KaraokeManifest {
        val owners = models.asReversed().mapNotNull { model -> model.npu?.let { it.file to model.tier } }.toMap()
        return copy(
            models = models.map { model ->
                model.copy(npu = model.npu.ownedBy(model.tier, owners), previousNpu = model.previousNpu.ownedBy(model.tier, owners))
            }
        )
    }

    private fun KaraokeNpuWeights?.ownedBy(
        tier: KaraokeModelTier,
        owners: Map<KaraokeRemoteFile, KaraokeModelTier>
    ): KaraokeNpuWeights? = this?.takeIf { owners.getOrDefault(it.file, tier) == tier }

    private fun KaraokeManifestModel.withInstalledNpu(
        installed: KaraokeNpuWeights?,
        isInstalled: (KaraokeRemoteFile) -> Boolean
    ): KaraokeManifestModel = when {
        npu == null -> copy(npu = installed, previousNpu = null)
        installed == null || installed.file == npu.file || isInstalled(npu.file) -> copy(previousNpu = null)
        else -> copy(previousNpu = installed)
    }
}

internal sealed interface KaraokeManifestResult {
    data class Usable(val manifest: KaraokeManifest) : KaraokeManifestResult

    /** 清单是给更新版本的应用准备的 */
    data object NeedsNewerApp : KaraokeManifestResult
    data object Invalid : KaraokeManifestResult
}

internal fun parseKaraokeManifest(text: String, supportedRuntimeId: String): KaraokeManifestResult {
    val root = try {
        JSONObject(text)
    } catch (_: JSONException) {
        return KaraokeManifestResult.Invalid
    }
    val schema = root.optInt("schema", 0)
    if (schema <= 0) return KaraokeManifestResult.Invalid
    if (schema > KARAOKE_MANIFEST_SCHEMA) return KaraokeManifestResult.NeedsNewerApp
    val runtime = root.optJSONObject("runtime") ?: return KaraokeManifestResult.Invalid
    val runtimeId = runtime.optString("id")
    if (runtimeId != supportedRuntimeId) return KaraokeManifestResult.NeedsNewerApp
    val packages = runtime.optJSONObject("packages") ?: return KaraokeManifestResult.Invalid
    val runtimePackages = parsePackages(packages)
    val entries = root.optJSONArray("models") ?: return KaraokeManifestResult.Invalid
    val models = (0 until entries.length()).mapNotNull { entries.optJSONObject(it)?.let(::parseModel) }
        .distinctBy { it.id }
    if (models.isEmpty()) return KaraokeManifestResult.Invalid
    val manifest = KaraokeManifest(runtimeId, runtimePackages, models, parseNpuPackages(root))
    return KaraokeManifestResult.Usable(manifest.withOwnNpuWeights())
}

private fun parsePackages(packages: JSONObject): Map<String, KaraokeRemoteFile> =
    packages.keys().asSequence().mapNotNull { key ->
        packages.optJSONObject(key)?.let { parseFile(it, MAX_RUNTIME_BYTES) }?.let { key to it }
    }.toMap()

private fun parseNpuPackages(root: JSONObject): Map<String, KaraokeRemoteFile> {
    val runtime = root.optJSONObject("npuRuntime")?.takeIf { it.optString("id") == KaraokeNpuCatalog.RUNTIME_ID }
    return runtime?.optJSONObject("packages")?.let(::parsePackages).orEmpty()
}

/** 与 [parseKaraokeManifest] 对应的写出格式 */
internal fun KaraokeManifest.toJson(): String {
    val entries = JSONArray()
    models.forEach { model ->
        entries.put(
            JSONObject().put("id", model.id).put("tier", model.tier.storageValue).putFile(model.file)
                .put("sampleRate", model.layout.sampleRate).put("fftSize", model.layout.fftSize)
                .put("hop", model.layout.hop).put("bins", model.layout.bins).put("frames", model.layout.frames)
                .put("gmacsPerSecond", model.gigaMacsPerSecond.toDouble()).put("memoryMb", model.memoryMb)
                .putOpt("npu", model.npu?.toJson())
                .putOpt("previousNpu", model.previousNpu?.toJson())
        )
    }
    return JSONObject().put("schema", KARAOKE_MANIFEST_SCHEMA)
        .put("runtime", JSONObject().put("id", runtimeId).put("packages", runtimePackages.toJson()))
        .put("npuRuntime", JSONObject().put("id", KaraokeNpuCatalog.RUNTIME_ID).put("packages", npuPackages.toJson()))
        .put("models", entries)
        .toString()
}

private fun KaraokeNpuWeights.toJson(): JSONObject = JSONObject().putFile(file).put("memoryMb", memoryMb)

private fun Map<String, KaraokeRemoteFile>.toJson(): JSONObject {
    val packages = JSONObject()
    forEach { (key, file) -> packages.put(key, JSONObject().putFile(file)) }
    return packages
}

private fun JSONObject.putFile(file: KaraokeRemoteFile): JSONObject =
    put("file", file.name).put("size", file.sizeBytes).put("sha256", file.sha256)

// 认不出的模型条目直接跳过，这样以后往清单里加新类型的模型不会让旧版本整体失效
private fun parseModel(entry: JSONObject): KaraokeManifestModel? {
    val id = entry.optString("id").takeIf(FileNamePattern::matches) ?: return null
    val tier = KaraokeModelTier.fromStorage(entry.optString("tier")) ?: return null
    val file = parseFile(entry, MAX_MODEL_BYTES) ?: return null
    val defaults = KaraokeStftLayout()
    val layout = KaraokeStftLayout(
        sampleRate = entry.optInt("sampleRate", defaults.sampleRate),
        fftSize = entry.optInt("fftSize", defaults.fftSize),
        hop = entry.optInt("hop", defaults.hop),
        bins = entry.optInt("bins", defaults.bins),
        frames = entry.optInt("frames", defaults.frames)
    )
    if (!layout.isUsable) return null
    val gigaMacs = entry.optDouble("gmacsPerSecond", 0.0).toFloat().takeIf { it.isFinite() && it >= 0f } ?: 0f
    return KaraokeManifestModel(
        id, tier, file, layout, gigaMacs, parseMemory(entry),
        parseNpu(entry.optJSONObject("npu")), parseNpu(entry.optJSONObject("previousNpu"))
    )
}

private fun parseMemory(entry: JSONObject): Int = entry.optInt("memoryMb", 0).coerceIn(0, MAX_MODEL_MEMORY_MB)

private fun parseNpu(entry: JSONObject?): KaraokeNpuWeights? {
    val file = entry?.let { parseFile(it, MAX_MODEL_BYTES) } ?: return null
    return KaraokeNpuWeights(file, parseMemory(entry))
}

private fun parseFile(entry: JSONObject, maxBytes: Long): KaraokeRemoteFile? {
    val name = entry.optString("file").takeIf(FileNamePattern::matches) ?: return null
    val size = entry.optLong("size", 0L).takeIf { it in 1..maxBytes } ?: return null
    val sha256 = entry.optString("sha256").lowercase().takeIf(Sha256Pattern::matches) ?: return null
    return KaraokeRemoteFile(name, size, sha256)
}
