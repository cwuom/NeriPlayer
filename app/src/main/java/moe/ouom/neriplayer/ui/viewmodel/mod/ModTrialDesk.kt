package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.authoring.ModTrial
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.engine.ScriptPosition

/** 一次试运行的结果，[text] 已经排好版 */
internal class ModTrialOutcome(val key: String, val text: String, val failed: Boolean, val millis: Long, val at: ScriptPosition?)

/** 编辑器里的“试运行”。一次只跑一项 */
@Stable
internal class ModTrialDesk(
    private val scope: CoroutineScope,
    private val trials: ModTrials,
    private val playing: () -> SongItem?
) {
    var running by mutableStateOf<String?>(null)
        private set
    var outcome by mutableStateOf<ModTrialOutcome?>(null)
        private set

    /** 有没有成功试过，引导里据此打勾 */
    var succeeded by mutableStateOf(false)
        private set

    private var work: Job? = null

    fun run(modId: String, trial: ModTrial, text: String) {
        if (running != null) return
        running = trial.key
        work = scope.launch {
            val result = trials.run(modId, trial, text, playing())
            val shown = withContext(Dispatchers.Default) { result.error ?: readable(result.value) }
            outcome = ModTrialOutcome(trial.key, shown, result.error != null, result.millis, result.at)
            if (result.error == null) succeeded = true
            running = null
        }
    }

    /** 换了一个模组，还没跑完的那次不再等，它的结果也不能显示在这一个下面 */
    fun clear() {
        work?.cancel()
        running = null
        outcome = null
        succeeded = false
    }
}

/** 单独的一段文本不带引号，其余按 JSON 排版。太长的只留开头 */
@OptIn(ExperimentalSerializationApi::class)
internal fun readable(value: JsonElement?): String {
    val text = when (value) {
        null, JsonNull -> "undefined"
        is JsonPrimitive -> value.content
        else -> pretty.encodeToString(JsonElement.serializer(), value)
    }
    return if (text.length <= MAX_SHOWN_CHARS) text else text.take(MAX_SHOWN_CHARS) + "\n…"
}

@OptIn(ExperimentalSerializationApi::class)
private val pretty = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}
private const val MAX_SHOWN_CHARS = 8_000
