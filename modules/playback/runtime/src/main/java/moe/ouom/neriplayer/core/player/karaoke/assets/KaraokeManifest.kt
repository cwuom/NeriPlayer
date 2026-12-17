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

internal data class KaraokeManifestModel(
    val id: String,
    val tier: KaraokeModelTier,
    val file: KaraokeRemoteFile,
    val layout: KaraokeStftLayout,
    val gigaMacsPerSecond: Float,
    /** 运行时额外占用的内存，0 表示清单里没有写 */
    val memoryMb: Int = 0
)

/**
 * 发布页上的清单：说明有哪些模型、各自的大小和校验值，以及运行库压缩包
 * 清单本身不被信任为代码来源，运行库是否可用只看应用内置的哈希
 */
internal data class KaraokeManifest(
    val runtimeId: String,
    val runtimePackages: Map<String, KaraokeRemoteFile>,
    val models: List<KaraokeManifestModel>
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
    val runtimePackages = packages.keys().asSequence().mapNotNull { abi ->
        packages.optJSONObject(abi)?.let { parseFile(it, MAX_RUNTIME_BYTES) }?.let { abi to it }
    }.toMap()
    val entries = root.optJSONArray("models") ?: return KaraokeManifestResult.Invalid
    val models = (0 until entries.length()).mapNotNull { entries.optJSONObject(it)?.let(::parseModel) }
        .distinctBy { it.id }
    if (models.isEmpty()) return KaraokeManifestResult.Invalid
    return KaraokeManifestResult.Usable(KaraokeManifest(runtimeId, runtimePackages, models))
}

/** 与 [parseKaraokeManifest] 对应的写出格式 */
internal fun KaraokeManifest.toJson(): String {
    val packages = JSONObject()
    runtimePackages.forEach { (abi, file) -> packages.put(abi, JSONObject().putFile(file)) }
    val entries = JSONArray()
    models.forEach { model ->
        entries.put(
            JSONObject().put("id", model.id).put("tier", model.tier.storageValue).putFile(model.file)
                .put("sampleRate", model.layout.sampleRate).put("fftSize", model.layout.fftSize)
                .put("hop", model.layout.hop).put("bins", model.layout.bins).put("frames", model.layout.frames)
                .put("gmacsPerSecond", model.gigaMacsPerSecond.toDouble()).put("memoryMb", model.memoryMb)
        )
    }
    return JSONObject().put("schema", KARAOKE_MANIFEST_SCHEMA)
        .put("runtime", JSONObject().put("id", runtimeId).put("packages", packages))
        .put("models", entries)
        .toString()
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
    val memoryMb = entry.optInt("memoryMb", 0).coerceIn(0, MAX_MODEL_MEMORY_MB)
    return KaraokeManifestModel(id, tier, file, layout, gigaMacs, memoryMb)
}

private fun parseFile(entry: JSONObject, maxBytes: Long): KaraokeRemoteFile? {
    val name = entry.optString("file").takeIf(FileNamePattern::matches) ?: return null
    val size = entry.optLong("size", 0L).takeIf { it in 1..maxBytes } ?: return null
    val sha256 = entry.optString("sha256").lowercase().takeIf(Sha256Pattern::matches) ?: return null
    return KaraokeRemoteFile(name, size, sha256)
}
