package moe.ouom.neriplayer.core.player.lyrics.align.assets

import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRemoteFile
import moe.ouom.neriplayer.core.player.karaoke.assets.MAX_MODEL_BYTES
import moe.ouom.neriplayer.core.player.karaoke.assets.parseFile
import moe.ouom.neriplayer.core.player.karaoke.assets.parsePackages
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import org.json.JSONException
import org.json.JSONObject

/** 应用能读懂的清单版本；更高的版本需要更新应用 */
internal const val LYRIC_ALIGN_MANIFEST_SCHEMA = 2

/** 符号编号在原生层用一个字节存 */
private const val MAX_SYMBOLS = 256

/** 中高端手机的主频下限，低于它时用小模型 */
private const val STANDARD_MIN_KHZ = 2_400_000
private const val STANDARD_MIN_MEMORY_MB = 3_500

/** 两个模型只差在速度和准确度，按机型自动选，不让用户挑 */
internal enum class LyricAlignTier(val storageValue: String) {
    STANDARD("standard"),
    LIGHT("light")
}

internal fun KaraokeDeviceProfile.lyricAlignTier(): LyricAlignTier {
    val fast = (coreMaxKhz.maxOrNull() ?: 0) >= STANDARD_MIN_KHZ && totalMemoryMb >= STANDARD_MIN_MEMORY_MB
    return if (fast) LyricAlignTier.STANDARD else LyricAlignTier.LIGHT
}

/** 模型每一刻输出的数：先是各个读音符号的得分，[voiced] 时后面还有一个，说的是有没有人在唱 */
internal data class ScoreLayout(
    /** 包括空白 */
    val symbols: Int,
    val voiced: Boolean
) {
    val columns: Int get() = if (voiced) symbols + 1 else symbols
}

/** 发布页上的清单；模型和读音表的符号编号必须对得上，所以总是一起更新 */
internal data class LyricAlignManifest(
    val runtimePackages: Map<String, KaraokeRemoteFile>,
    val models: Map<LyricAlignTier, KaraokeRemoteFile>,
    val pronunciation: KaraokeRemoteFile,
    val scores: ScoreLayout,
    /** 和 [models] 分开训练的另一个模型，没有行时间的歌词由两边互相核对；以前发布的清单里没有 */
    val second: KaraokeRemoteFile? = null
) {
    /** 没有这一档时用另一档 */
    fun modelFor(tier: LyricAlignTier): KaraokeRemoteFile = models[tier] ?: models.values.first()
}

internal sealed interface LyricAlignManifestResult {
    data class Usable(val manifest: LyricAlignManifest) : LyricAlignManifestResult

    /** 清单是给更新版本的应用准备的 */
    data object NeedsNewerApp : LyricAlignManifestResult
    data object Invalid : LyricAlignManifestResult
}

internal fun parseLyricAlignManifest(text: String, supportedRuntimeId: String): LyricAlignManifestResult = try {
    val root = JSONObject(text)
    val schema = root.getInt("schema")
    when {
        schema <= 0 -> LyricAlignManifestResult.Invalid
        // 以后的清单里有哪些字段还不知道，不能先去读
        schema > LYRIC_ALIGN_MANIFEST_SCHEMA -> LyricAlignManifestResult.NeedsNewerApp
        else -> readSupported(root, supportedRuntimeId)
    }
} catch (_: JSONException) {
    LyricAlignManifestResult.Invalid
}

private fun readSupported(root: JSONObject, supportedRuntimeId: String): LyricAlignManifestResult {
    val runtime = root.getJSONObject("runtime")
    if (runtime.getString("id") != supportedRuntimeId) return LyricAlignManifestResult.NeedsNewerApp
    return readManifest(root, runtime)?.let(LyricAlignManifestResult::Usable) ?: LyricAlignManifestResult.Invalid
}

private fun readManifest(root: JSONObject, runtime: JSONObject): LyricAlignManifest? {
    val entries = root.getJSONObject("models")
    val models = LyricAlignTier.entries.mapNotNull { tier ->
        entries.optJSONObject(tier.storageValue)?.let { parseFile(it, MAX_MODEL_BYTES) }?.let { tier to it }
    }.toMap()
    val pronunciation = root.requireFile("pronunciation")
    val symbols = root.getInt("symbols")
    if (models.isEmpty() || symbols !in 2..MAX_SYMBOLS) return null
    val second = if (root.has("second")) root.requireFile("second") else null
    // 第 1 版清单的模型不分辨有没有人在唱
    val scores = ScoreLayout(symbols, voiced = root.optBoolean("voicing"))
    return LyricAlignManifest(parsePackages(runtime.getJSONObject("packages")), models, pronunciation, scores, second)
}

private fun JSONObject.requireFile(name: String): KaraokeRemoteFile =
    parseFile(getJSONObject(name), MAX_MODEL_BYTES) ?: throw JSONException("Unusable file: $name")
