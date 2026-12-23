package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.mod.broker.ModDialog
import moe.ouom.neriplayer.mod.broker.ModRemoval
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.mod.broker.data.ModConsentAction
import moe.ouom.neriplayer.mod.broker.data.ModConsentRequest
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.hook.ModRefusal
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType

enum class ModNoticeKind {
    /** 模组说的话，[ModNotice.modName] 一定要一起显示，用户才知道不是应用在说 */
    MESSAGE,
    COPIED, REFUSED_PLAY, REFUSED_DOWNLOAD,
    /** 队列里每一首都不让放 */
    REFUSED_QUEUE,
    FAILED
}

/** 底部冒出来的一句话。[text] 是模组说的话或歌名 */
data class ModNotice(val kind: ModNoticeKind, val modName: String = "", val text: String = "", val trouble: ModTrouble? = null)

enum class ModQuestionKind {
    /** 标题和内容都是模组写的 */
    DIALOG,
    /** 模组想打开网页，[ModQuestion.message] 是完整地址 */
    OPEN_PAGE,
    /** 从平台账号里删歌：[ModQuestion.title] 是歌单名，[ModQuestion.platform] 是平台，[ModQuestion.lines] 是要删的歌 */
    REMOVE_FROM_PLAYLIST,
    /** 在平台账号里取消喜欢 */
    UNLIKE,
    /** 模组用到一项没有给它的权限：[ModQuestion.right] 是编号，[ModQuestion.reason] 是模组写的理由 */
    GRANT_RIGHT,
    /** 模组想打开自己的一个开关，标题和说明都是模组写的 */
    TURN_ON_OPTION,
    /** 删掉一张本地歌单：[ModQuestion.title] 是歌单名，[ModQuestion.count] 是里面有几首 */
    DELETE_PLAYLIST,
    /** 删掉下载好的文件，[ModQuestion.lines] 是歌名 */
    DELETE_DOWNLOADS,
    START_DOWNLOADS
}

data class ModChoice(val title: String, val detail: String = "")

/** 等用户回答的一个弹窗。每个只能答一次，之后再调用什么也不做 */
class ModQuestion internal constructor(
    val kind: ModQuestionKind, val modName: String, private val dialog: ModDialog, val platform: String = "", val lines: List<String> = emptyList(),
    val choices: List<ModChoice> = dialog.items.map { ModChoice(it.title, it.detail) },
    val count: Int = lines.size, val right: String = "", val reason: String = "",
    /** 问过几次以后才给出“不再提示” */
    val canMute: Boolean = false
) {
    val title: String get() = dialog.title
    val message: String get() = dialog.message
    val confirmLabel: String get() = dialog.confirm
    val cancelLabel: String get() = dialog.cancel
    private val values = HashMap(dialog.defaults())
    val fields: List<ModField> = dialog.fields.map { ModField.of(it, values[it.key]) }
    private val answer = CompletableDeferred<JsonElement?>()

    fun setText(key: String, value: String) {
        values[key] = JsonPrimitive(value.take(ModField.MAX_TEXT_CHARS))
    }

    fun setSwitch(key: String, isOn: Boolean) {
        values[key] = JsonPrimitive(isOn)
    }

    fun setNumber(key: String, value: Double) {
        dialog.fields.firstOrNull { it.key == key }?.let { values[key] = JsonPrimitive(ModField.rounded(it, value)) }
    }

    fun confirm() {
        answer.complete(if (dialog.fields.isEmpty()) JsonPrimitive(true) else JsonObject(values.toMap()))
    }

    fun pick(index: Int) {
        dialog.items.getOrNull(index)?.let { answer.complete(it.answer) }
    }

    fun dismiss() {
        answer.complete(null)
    }

    /** 不同意，以后也别再问 */
    fun mute() {
        answer.complete(MUTED)
    }

    internal suspend fun await(): JsonElement? = answer.await()

    internal companion object {
        val MUTED = JsonPrimitive("never")
    }
}

/** 交给下载管理做的一件事，用户已经同意了。做完调用一次 [finish]，说成了几首 */
class ModDownloadJob internal constructor(val songs: List<Song>) {
    private val result = CompletableDeferred<Int>()

    fun finish(count: Int) {
        result.complete(count)
    }

    internal suspend fun await(): Int = result.await()
}

/** 模组和它的操作要显示出来的东西，由界面实现，除了震动都在主线程调用 */
interface ModSurface {
    fun say(notice: ModNotice)

    /** null 表示收起正在显示的那个，不管用户答没答 */
    fun show(question: ModQuestion?)
    fun copy(text: String)
    fun open(url: String)
    fun share(text: String)

    /** 排进平时的下载队列，其他管下载的模组照样会过问。数的是真的排进去的 */
    fun startDownloads(job: ModDownloadJob)

    /** 连同文件一起删 */
    fun deleteDownloads(job: ModDownloadJob)

    /** 应用自己的几种震动：tick、click、confirm、heavy。返回这台设备有没有震。可能在任何线程上调用，下面那个也是 */
    fun vibrate(preset: String): Boolean

    /** 震、停、震……各多少毫秒 */
    fun vibrate(pattern: List<Long>): Boolean
}

/** 同一时间只有一个弹窗，后来的排队 */
internal class HostScreen(
    private val main: CoroutineDispatcher, private val nowMs: () -> Long, private val launch: (suspend () -> Unit) -> Unit
) : ModScreen {
    /** 界面还没准备好时，模组的弹窗按关掉处理 */
    @Volatile
    var surface: ModSurface? = null
    private val turn = Mutex()

    /** 只在主线程上碰 */
    private val refusals = HashMap<ModHook, Long>()

    override fun toast(modName: String, message: String) = say(ModNotice(ModNoticeKind.MESSAGE, modName, message))

    fun say(notice: ModNotice) = launch { withContext(main) { surface?.say(notice) } }

    /** 一次下载很多首时可能连着拦下好几首，说一次就够了。只有真的说了才重新计时 */
    fun refused(refusal: ModRefusal) = launch {
        withContext(main) {
            val last = refusals[refusal.hook]
            if (!visible || last != null && nowMs() - last < REFUSAL_QUIET_MS) return@withContext
            refusals[refusal.hook] = nowMs()
            val kind = if (refusal.hook == ModHook.BeforeDownload) ModNoticeKind.REFUSED_DOWNLOAD else ModNoticeKind.REFUSED_PLAY
            surface?.say(ModNotice(kind, refusal.modName, refusal.title))
        }
    }

    /** 应用是不是正在用户眼前。在后台自动切歌时不弹提示 */
    val isShown = MutableStateFlow(false)
    override val visible: Boolean get() = isShown.value && surface != null

    /** 等太久说明人已经走开，算没有同意，不让弹窗一直挡着 */
    override suspend fun consent(question: ModConsent): ModConsentAnswer {
        val name = question.mod.manifest.name
        val request = when (val wish = question.wish) {
            is ModWish.Permission -> {
                // iOS 上开了也没有用的那些不问，不然用户同意了还是做不到
                if (wish.permission in unsupportedOnApple) return ModConsentAnswer.Deny
                val hosts = if (wish.permission == ModPermission.Network) question.mod.manifest.networkHosts + question.mod.serverHosts else emptyList()
                ModQuestion(
                    ModQuestionKind.GRANT_RIGHT, name, ModDialog(""), lines = hosts, right = wish.permission.id, reason = question.reason, canMute = question.canMute
                )
            }
            is ModWish.Option -> ModQuestion(
                ModQuestionKind.TURN_ON_OPTION, name, ModDialog(wish.setting.title, wish.setting.description), reason = question.reason, canMute = question.canMute
            )
        }
        return when (withTimeoutOrNull(CONSENT_WAIT_MS) { ask(request) }) {
            null -> ModConsentAnswer.Deny
            ModQuestion.MUTED -> ModConsentAnswer.Never
            else -> ModConsentAnswer.Allow
        }
    }

    /** 会删掉文件、歌单，或者要用流量的事 */
    suspend fun confirm(modName: String, request: ModConsentRequest): Boolean {
        val kind = when (request.action) {
            ModConsentAction.DeletePlaylist -> ModQuestionKind.DELETE_PLAYLIST
            ModConsentAction.DeleteDownloads -> ModQuestionKind.DELETE_DOWNLOADS
            ModConsentAction.StartDownloads -> ModQuestionKind.START_DOWNLOADS
        }
        val names = request.songs.map { listOf(it.name, it.artist).filter(String::isNotBlank).joinToString(" - ") }
        return ask(ModQuestion(kind, modName, ModDialog(request.title), lines = names, count = request.songCount)) != null
    }

    /** 把 [songs] 交给下载管理，返回做成了几首。应用还没开好时做不了 */
    suspend fun hand(songs: List<Song>, task: ModSurface.(ModDownloadJob) -> Unit): Int {
        val job = ModDownloadJob(songs)
        withContext(main) { (surface ?: throw IOException("the app is not ready yet, try again later")).task(job) }
        return job.await()
    }

    override suspend fun ask(modName: String, dialog: ModDialog): JsonElement? = ask(ModQuestion(ModQuestionKind.DIALOG, modName, dialog))

    suspend fun ask(question: ModQuestion): JsonElement? = turn.withLock {
        withContext(main) {
            val shown = surface ?: return@withContext null
            shown.show(question)
            try {
                question.await()
            } finally {
                // 模组中途被停用时，还没回答的弹窗也一起收走
                shown.show(null)
            }
        }
    }

    override suspend fun copy(modName: String, text: String) = withContext(main) {
        surface?.copy(text)
        surface?.say(ModNotice(ModNoticeKind.COPIED, modName))
        Unit
    }

    override suspend fun open(modName: String, url: String): Boolean {
        if (ask(ModQuestion(ModQuestionKind.OPEN_PAGE, modName, ModDialog("", url))) == null) return false
        withContext(main) { surface?.open(url) }
        return true
    }

    override suspend fun share(text: String) = withContext(main) {
        surface?.share(text)
        Unit
    }

    override suspend fun confirmRemoval(modName: String, removal: ModRemoval): Boolean {
        val kind = if (removal.playlist == null) ModQuestionKind.UNLIKE else ModQuestionKind.REMOVE_FROM_PLAYLIST
        return ask(ModQuestion(kind, modName, ModDialog(removal.playlist.orEmpty()), removal.platform, removal.songs)) != null
    }

    private companion object {
        const val REFUSAL_QUIET_MS = 4_000L
        const val CONSENT_WAIT_MS = 60_000L
    }
}

enum class ModFieldKind { TOGGLE, SELECT, SLIDER, TEXT, BUTTON }

data class ModOption(val value: String, val title: String)

/** 模组声明的一个设置项和它现在的值 */
data class ModField(
    val key: String, val kind: ModFieldKind, val title: String, val detail: String, val options: List<ModOption>,
    val min: Double, val max: Double, val step: Double, val text: String, val isOn: Boolean, val number: Double
) {
    internal companion object {
        const val MAX_TEXT_CHARS = 2_000
        private const val FREE_STEPS = 10_000

        fun of(setting: ModSetting, saved: JsonPrimitive?): ModField {
            val value = saved ?: setting.default
            return ModField(
                setting.key, ModFieldKind.entries[setting.type.ordinal], setting.title, setting.description,
                setting.options.map { ModOption(it.value, it.title) }, setting.min, setting.max, setting.step,
                text = value?.content.orEmpty(), isOn = value?.content == "true",
                number = value?.content?.toDoubleOrNull()?.takeIf { setting.type == ModSettingType.Slider && it.isFinite() }
                    ?.coerceIn(setting.min, setting.max) ?: setting.min
            )
        }

        /** 按步长取整，避免把 0.30000001 这样的数交给模组。没有步长时分成一万份 */
        fun rounded(setting: ModSetting, value: Double): Double {
            val step = if (setting.step > 0.0) setting.step else (setting.max - setting.min) / FREE_STEPS
            if (step <= 0.0) return setting.min
            val stepped = setting.min + kotlin.math.round((value - setting.min) / step) * step
            val digits = (kotlin.math.ceil(-kotlin.math.log10(step)).toInt() + 2).coerceIn(0, 12)
            val scale = (1..digits).fold(1.0) { product, _ -> product * 10 }
            return (kotlin.math.round(stepped * scale) / scale).coerceIn(setting.min, setting.max)
        }
    }
}
