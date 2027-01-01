package moe.ouom.neriplayer.kmp.sound

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsBuiltInPresets
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsInactiveReason
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsRuntimeContext
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettingsCodec
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSound
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsUserPreset
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.effects.AutoEqImportResult
import moe.ouom.neriplayer.data.model.playback.effects.normalized
import moe.ouom.neriplayer.data.model.playback.effects.parseAutoEqText
import moe.ouom.neriplayer.data.model.playback.effects.profileFor
import moe.ouom.neriplayer.data.model.playback.effects.remixesChannels
import moe.ouom.neriplayer.data.model.playback.effects.resolveDsp
import moe.ouom.neriplayer.data.model.playback.effects.responseCurve
import moe.ouom.neriplayer.data.model.playback.effects.withAutoEqImport
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import kotlinx.serialization.json.Json

/** 交给音效引擎的一组参数。[isActive] 为假时声音原样通过；[remixesChannels] 是左右声道重新混过，空间音频的摆法对不上 */
class SoundPlan(val isActive: Boolean, val params: FloatArray, val remixesChannels: Boolean)

/** [category] 是 STYLE、TONE、SCENE 或 DEVICE，[sound] 是完整的参数 */
class SoundPreset(val id: String, val category: String, val sound: String)

/** 套用耳机校正之后的声音。[bands] 为 0 表示导入的是十段曲线 */
class SoundCorrection(val sound: String, val bands: Int, val skipped: Int)

/** [path] 是它在 AutoEq 仓库里的位置，也用来区分同名的几份 */
class Headphone(val name: String, val source: String, val path: String)

/** 能长期留着的一小段文字，用来缓存耳机型号表 */
internal interface TextCache {
    suspend fun load(name: String): String?
    suspend fun save(name: String, value: String?)
}

/**
 * 音效的数值部分。预设、余量、曲线和引擎参数都直接用安卓那份代码算，两边调出来的声音一样。
 *
 * 设置以 JSON 往来，格式就是安卓存的那一份，备份和分享码能互通
 */
class SoundStudio internal constructor(private val http: HttpTransport, private val cache: TextCache) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
        encodeDefaults = true
    }

    private var headphones: List<Headphone>? = null

    val presets: List<SoundPreset> by lazy {
        AudioEffectsBuiltInPresets.map { SoundPreset(it.id, it.category.name, encode(it.sound)) }
    }

    /**
     * [route] 是 speaker、wired、bluetooth、usb、hdmi 或 other；[device] 是输出设备的名字
     *
     * [besideSpatialAudio] 是正由空间音频铺开的歌用的：宽度、环绕、混响和低频的位置都交给它
     */
    fun plan(settings: String, route: String, device: String?, besideSpatialAudio: Boolean): SoundPlan {
        val output = AudioOutputRoute.fromStorageValue(route) ?: AudioOutputRoute.OTHER
        val key = device?.takeIf { output.supportsDeviceProfiles }?.let { "${output.storageValue}:$it" }
        val parsed = AudioEffectsSettingsCodec.decodeOrNull(settings) ?: AudioEffectsSettings()
        val result = parsed.resolveDsp(AudioEffectsRuntimeContext(output, deviceKey = key, spatialAudio = besideSpatialAudio))
        val remixes = parsed.profileFor(output, key).let { it.enabled && it.sound.remixesChannels }
        return SoundPlan(result.active && result.inactiveReason != AudioEffectsInactiveReason.NEUTRAL, result.params, remixes)
    }

    /** 20 赫兹到 2 万赫兹按对数取 [points] 个点，每个点放大多少分贝 */
    fun curve(sound: String, points: Int): FloatArray = decode(sound).responseCurve(points).let { curve -> FloatArray(curve.size) { curve[it].second } }

    /** 分享码是安卓那边的一段 JSON；认不出来返回空 */
    fun sharedPreset(code: String): SoundPreset? =
        AudioEffectsSettingsCodec.decodeUserPresetOrNull(code)?.let { SoundPreset(it.name, "MINE", encode(it.sound)) }

    fun shareCode(name: String, sound: String): String =
        AudioEffectsSettingsCodec.encodeUserPreset(AudioEffectsUserPreset(id = "shared", name = name, sound = decode(sound)))

    /** 把 AutoEq 的文本套到 [sound] 上；没有一条能用的返回空 */
    fun correction(text: String, sound: String): SoundCorrection? {
        val result = parseAutoEqText(text)
        val applied = encode(decode(sound).withAutoEqImport(result))
        return when (result) {
            is AutoEqImportResult.Parametric -> SoundCorrection(applied, result.bands.size, result.skippedFilters)
            is AutoEqImportResult.Graphic -> SoundCorrection(applied, 0, 0)
            AutoEqImportResult.Invalid -> null
        }
    }

    /** AutoEq 收录的耳机。型号表一周更新一次，断网时用旧的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun headphones(keyword: String): List<Headphone> = guarded {
        val words = keyword.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) emptyList() else allHeadphones()
            .filter { item -> val name = item.name.lowercase(); words.all { it in name } }
            .sortedBy { it.name.length }
            .take(MAX_RESULTS)
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun correctionText(headphone: Headphone): String = guarded { fetch(headphone.path) }

    private suspend fun allHeadphones(): List<Headphone> {
        headphones?.let { return it }
        val saved = cache.load(KEY_INDEX)
        val savedAt = saved?.substringBefore('\n')?.toLongOrNull() ?: 0L
        val now = Clock.System.now().toEpochMilliseconds()
        val old = saved?.substringAfter('\n')?.let(::parseHeadphones).orEmpty()
        if (old.isNotEmpty() && now - savedAt in 0 until REFRESH_MS) return old.also { headphones = it }
        val text = try {
            fetch("INDEX.md")
        } catch (error: NeriException) {
            if (old.isNotEmpty()) return old.also { headphones = it }
            throw error
        }
        val fresh = parseHeadphones(text)
        if (fresh.isEmpty()) {
            if (old.isEmpty()) throw NeriException(ErrorKind.BAD_RESPONSE, "AutoEq index")
            return old
        }
        cache.save(KEY_INDEX, "$now\n$text")
        return fresh.also { headphones = it }
    }

    private suspend fun fetch(path: String): String {
        val response = http.execute(HttpRequest(url = RESULTS + path))
        if (response.status != 200) throw NeriException(ErrorKind.BAD_RESPONSE, "AutoEq HTTP ${response.status}")
        return response.text()
    }

    private fun encode(sound: AudioEffectsSound): String = json.encodeToString(AudioEffectsSound.serializer(), sound)

    private fun decode(sound: String): AudioEffectsSound =
        runCatching { json.decodeFromString(AudioEffectsSound.serializer(), sound).normalized() }.getOrDefault(AudioEffectsSound())

    internal companion object {
        private const val RESULTS = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/"
        private const val KEY_INDEX = "autoeq_index"
        private const val REFRESH_MS = 7 * 86_400_000L
        private const val MAX_RESULTS = 200
        private val Entry = Regex("""- \[(.+)]\(\./([^?#\\]+)\) by (.+)""")

        /** 每行一个型号，文件夹最后一段就是型号名 */
        fun parseHeadphones(text: String): List<Headphone> = text.lineSequence().mapNotNull { line ->
            val (name, folder, source) = Entry.matchEntire(line.trim())?.destructured ?: return@mapNotNull null
            val segments = folder.split('/')
            if (segments.size != 3 || segments.any { it.isBlank() || it == "." || it == ".." }) return@mapNotNull null
            Headphone(name, source, "$folder/${segments.last()}%20ParametricEQ.txt")
        }.toList()
    }
}
