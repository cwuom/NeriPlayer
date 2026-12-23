package moe.ouom.neriplayer.mod.workshop

import kotlin.math.roundToLong
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.authoring.AppText
import moe.ouom.neriplayer.mod.authoring.ModTrialResult
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.authoring.StageLight
import moe.ouom.neriplayer.mod.authoring.StagePicture
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.runtime.ModLogLine
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.trace.TraceEntry
import moe.ouom.neriplayer.mod.trace.TraceGroup
import moe.ouom.neriplayer.mod.trace.TraceResult
import moe.ouom.neriplayer.mod.trace.TraceTrial

/**
 * 试运行一个模组，看它画成什么样，调它的设置和存下的数据
 *
 * 每件事都先经过 [open]，没有交给 AI 的模组在那里就被拦下了
 */
class WorkshopBench internal constructor(
    private val manager: ModManager, private val trials: ModTrials, private val patienceMillis: Long, private val open: (String) -> InstalledMod
) {
    fun parts(mod: InstalledMod): List<String> = trials.of(mod).map { it.key }

    /** 走的是用户平时用它的那条路，权限没给的照样不能用。[given] 换掉平时给模组的内容 */
    suspend fun run(id: String, part: String, text: String, given: JsonObject): Pair<ModTrialResult, List<ModLogLine>> {
        val mod = running(id)
        val trial = trials.find(mod, part) ?: throw WorkshopRefusal(
            "This mod has no part \"$part\". Available: ${parts(mod).joinToString().ifEmpty { "none" }}."
        )
        val seen = lastLine(id)
        // 等不到结果或者 AI 工具断开时，它开着的弹窗和请求跟着一起收走，不会留在手机上
        val result = withTimeoutOrNull(patienceMillis) {
            withContext(TraceTrial) { trials.run(id, trial, text, playing = null, given, ModTrigger.Trial) }
        } ?: ModTrialResult(
            null, "Stopped after ${patienceMillis / 1000} seconds. If it opened a dialog, nobody answered it on the phone.", patienceMillis
        )
        return result to newLines(id, seen)
    }

    /** [after] 之后的日志，传 0 取全部 */
    fun logs(id: String, after: Long): List<ModLogLine> = newLines(open(id).id, after)

    /** 它做过什么，新的在前面。模组不能读歌单时，歌单和歌的名字是应用自己查到的，不能从这里漏给 AI */
    suspend fun trace(id: String, group: TraceGroup?, refused: Boolean, since: Long): List<TraceEntry> {
        val mod = open(id)
        val named = mod.isGranted(ModPermission.LibraryRead)
        return manager.traces.view(mod.id).refresh().orEmpty().filter { entry ->
            (group == null || entry.group == group) && (!refused || entry.result == TraceResult.Refused) && entry.until > since
        }.map { entry -> if (named || !entry.name.startsWith("library.")) entry else entry.copy(subject = null) }
    }

    // ---------- 外观 ----------

    suspend fun picture(id: String, light: StageLight): StagePicture = trials.stage.picture(running(id), light)

    suspend fun texts(query: String): List<AppText> = trials.stage.texts(query)

    // ---------- 设置 ----------

    suspend fun settings(id: String): List<Pair<ModSetting, JsonPrimitive?>> {
        val mod = open(id)
        val values = manager.settings(mod.id)
        return mod.manifest.settings.map { it to values[it.key] }
    }

    /** 和用户在设置页里能选的一样，选不出来的值不收 */
    suspend fun change(id: String, key: String, value: JsonElement) =
        manager.setSetting(id, key, wanted(id, key, value)) { wanted(id, key, value) }

    /** 排队等着写的时候，用户可能收回了它，或者换了一版没有这一项的，所以写之前还要再问一遍 */
    private fun wanted(id: String, key: String, value: JsonElement): JsonPrimitive {
        val settings = open(id).manifest.settings
        val setting = settings.firstOrNull { it.key == key }
            ?: throw WorkshopRefusal("There is no setting \"$key\". Available: ${settings.joinToString { it.key }.ifEmpty { "none" }}.")
        val wanted = value as? JsonPrimitive
        if (wanted == null || !accepts(setting, wanted)) throw WorkshopRefusal("\"$key\" takes ${expected(setting)}.")
        return if (setting.type == ModSettingType.Slider) onStep(setting, wanted.double) else wanted
    }

    /** 手机上的滑块只能停在刻度上 */
    private fun onStep(setting: ModSetting, value: Double): JsonPrimitive {
        if (setting.step <= 0.0) return JsonPrimitive(value)
        val steps = ((value - setting.min) / setting.step).roundToLong()
        val exact = setting.min.toBigDecimal() + steps.toBigDecimal() * setting.step.toBigDecimal()
        return JsonPrimitive(exact.toDouble().coerceAtMost(setting.max))
    }

    private fun accepts(setting: ModSetting, value: JsonPrimitive): Boolean = when (setting.type) {
        ModSettingType.Switch -> !value.isString && value.booleanOrNull != null
        ModSettingType.Select -> value.isString && setting.options.any { it.value == value.content }
        ModSettingType.Slider -> !value.isString && value.doubleOrNull.let { it != null && it in setting.min..setting.max }
        ModSettingType.Text -> value.isString && value.content.length <= MAX_TEXT_CHARS
        ModSettingType.Button -> false
    }

    private fun expected(setting: ModSetting): String = when (setting.type) {
        ModSettingType.Switch -> "true or false"
        ModSettingType.Select -> "one of ${setting.options.joinToString { it.value }}"
        ModSettingType.Slider -> "a number from ${setting.min} to ${setting.max}"
        ModSettingType.Text -> "a text of up to $MAX_TEXT_CHARS characters"
        ModSettingType.Button -> "no value, press it with mod_run and the part button.${setting.key}"
    }

    // ---------- 存下的数据 ----------

    suspend fun storage(id: String): JsonObject = manager.storage(open(id).id)

    /** [value] 为空时删掉这一项 */
    suspend fun store(id: String, key: String, value: JsonElement?) = changeStorage(id) { if (value == null) it - key else it + (key to value) }

    suspend fun clear(id: String) = changeStorage(id) { emptyMap() }

    private suspend fun changeStorage(id: String, change: (JsonObject) -> Map<String, JsonElement>) = manager.changeStorage(open(id).id) {
        open(id)
        JsonObject(change(it))
    }

    // ----------

    private fun running(id: String): InstalledMod {
        val mod = open(id)
        if (!mod.running) throw WorkshopRefusal(
            if (mod.halt != null) "NeriPlayer stopped this mod: ${mod.haltMessage}. Fix the cause and write it again."
            else "The user has turned this mod off. Ask them to turn it on."
        )
        return mod
    }

    internal fun lastLine(id: String): Long = manager.logs.of(id).lastOrNull()?.sequence ?: 0L

    internal fun newLines(id: String, after: Long): List<ModLogLine> = manager.logs.of(id).filter { it.sequence > after }

    private companion object {
        const val MAX_TEXT_CHARS = 2_000
    }
}
