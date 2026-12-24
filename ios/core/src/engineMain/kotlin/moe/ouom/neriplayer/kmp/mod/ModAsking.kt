package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModDialogButton
import moe.ouom.neriplayer.mod.dialog.ModDialogField
import moe.ouom.neriplayer.mod.dialog.ModDialogIcon
import moe.ouom.neriplayer.mod.dialog.ModDialogItem
import moe.ouom.neriplayer.mod.dialog.ModDialogStyle
import moe.ouom.neriplayer.mod.dialog.ModProgress
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType

/** 列表里的一行，[index] 是它在模组给的列表里排第几。[isHeading] 是分组的小标题，点不了 */
data class ModChoice(
    val index: Int, val title: String, val detail: String = "", val shapes: List<ModShape> = emptyList(), val isHeading: Boolean = false
)

/** 表单里的几选几 */
data class ModPick(
    val key: String, val title: String, val detail: String, val choices: List<ModChoice>, val isMultiple: Boolean, val min: Int, val max: Int
) {
    /** 能选的一共有几个 */
    val size: Int get() = choices.count { !it.isHeading }
}

/** 表单的一段：控件、一组选项或者小标题，三样里只有一样 */
class ModFormPart internal constructor(val field: ModField? = null, val pick: ModPick? = null, val heading: String? = null)

/** 标题上方的图标。[isOwn] 是模组自己的样子，否则画 [shapes] */
data class ModBadge(val isOwn: Boolean, val shapes: List<ModShape>) {
    internal companion object {
        fun of(icon: ModDialogIcon) = when (icon) {
            ModDialogIcon.Own -> ModBadge(true, emptyList())
            is ModDialogIcon.Drawn -> ModBadge(false, icon.icon.shapes())
        }
    }
}

/** [isWide] 是横幅，否则是方形。[detail] 念给看不见的人听 */
data class ModPicture(val url: String, val isWide: Boolean, val detail: String)

data class ModAnswer(val title: String, val isDangerous: Boolean)

internal fun ModIcon.shapes(): List<ModShape> = layers.map(ModShape::of)

/** 等用户回答的一个弹窗。每个只能答一次，之后再调用什么也不做。填到一半的内容也记在这里，界面重建时不会丢 */
class ModQuestion internal constructor(
    val kind: ModQuestionKind, val modName: String, private val dialog: ModDialog, val platform: String = "", val lines: List<String> = emptyList(),
    val count: Int = lines.size, val right: String = "", val reason: String = "",
    /** 问过几次以后才给出“不再提示” */
    val canMute: Boolean = false
) {
    val title: String get() = dialog.title
    val message: String get() = dialog.message
    val confirmLabel: String get() = dialog.confirm
    val cancelLabel: String get() = dialog.cancel

    /** 从底部升起的面板，否则是屏幕中间的弹窗 */
    val isSheet: Boolean get() = dialog.style == ModDialogStyle.Sheet
    val owner: ModLook? = dialog.owner?.let(ModManifest::look)

    /** 中间画的是模组的这一页，填好的内容由 [ModPageSession] 记着 */
    val page: ModPageLink? = dialog.page?.let { page -> dialog.owner?.let { ModPageLink(it.id, page) } }

    /** 界面打开那一页以后放进来，回答时要用到里面填的内容 */
    var session: ModPageSession? = null
    val badge: ModBadge? = dialog.icon?.let(ModBadge::of)
    val picture: ModPicture? = dialog.image?.let { ModPicture(it.url, it.wide, it.description) }

    /** 换掉确认按钮的一个或两个，第一个是主按钮 */
    val answers: List<ModAnswer> = dialog.buttons.map { ModAnswer(it.title, it.danger) }

    /** 点一行就算回答 */
    val choices: List<ModChoice> = choicesOf(dialog.items)
    private val values = HashMap(dialog.defaults())
    private val picked = HashMap<String, Set<Int>>().apply { dialog.choices.forEach { put(it.key, it.picked) } }
    val parts: List<ModFormPart> = dialog.fields.map { field ->
        when (field) {
            is ModDialogField.Control -> ModFormPart(field = ModField.of(field.setting, values[field.setting.key]))
            is ModDialogField.Heading -> ModFormPart(heading = field.title)
            is ModDialogField.Choice -> ModFormPart(
                pick = ModPick(field.key, field.title, field.description, choicesOf(field.options), field.multiple, field.min, field.max)
            )
        }
    }
    private val answer = CompletableDeferred<JsonElement?>()

    /** 列表点一行就回答了，除非模组另外写了按钮 */
    val needsButton: Boolean get() = dialog.items.all(ModDialogItem::heading) || dialog.buttons.isNotEmpty()

    /** 一屏放不下的列表才值得搜 */
    val isSearchable: Boolean get() = choices.size + dialog.choices.sumOf { it.options.size } > SEARCH_ROWS

    // region 填写

    /** 现在填的是什么 */
    fun field(key: String): ModField? = dialog.settings.firstOrNull { it.key == key }?.let { ModField.of(it, values[key]) }

    fun setText(key: String, value: String) {
        values[key] = JsonPrimitive(value.take(ModField.MAX_TEXT_CHARS))
    }

    fun setSwitch(key: String, isOn: Boolean) {
        values[key] = JsonPrimitive(isOn)
    }

    fun setNumber(key: String, value: Double) {
        dialog.settings.firstOrNull { it.key == key }?.let { values[key] = JsonPrimitive(ModField.rounded(it, value)) }
    }

    /** 选中了哪几个，从小到大 */
    fun picked(key: String): List<Int> = picked[key].orEmpty().sorted()

    /** 选够了 [ModPick.max] 个以后，没选的不能再选 */
    fun canPick(key: String, index: Int): Boolean {
        val choice = choice(key) ?: return false
        return !choice.multiple || index in picked[key].orEmpty() || picked[key].orEmpty().size < choice.max
    }

    fun toggle(key: String, index: Int) {
        val choice = choice(key)?.takeIf { canPick(key, index) } ?: return
        val before = picked[key].orEmpty()
        picked[key] = when {
            !choice.multiple -> setOf(index)
            index in before -> before - index
            else -> before + index
        }
    }

    /** 搜索时只动看得到的那些 */
    fun pickAll(key: String, indexes: List<Int>, wanted: Boolean) {
        val before = picked[key].orEmpty()
        picked[key] = if (wanted) before + indexes else before - indexes.toSet()
    }

    /** 每组都选够了才能确认 */
    val isComplete: Boolean get() = dialog.choices.all { picked[it.key].orEmpty().size >= it.min }

    private fun choice(key: String): ModDialogField.Choice? = dialog.choices.firstOrNull { it.key == key }

    // endregion

    // region 回答

    /** 确认，或者按了模组写的第一个按钮 */
    fun confirm() = press(0)

    /** 那一页自己关掉了，它交出来的就是回答 */
    fun finish() {
        answer.complete(session?.answer ?: JsonNull)
    }

    /** 按了模组写的第几个按钮 */
    fun press(index: Int) {
        val button = dialog.buttons.getOrNull(index)
        val all = JsonObject(session?.values.orEmpty() + values + dialog.choices.associate { it.key to picks(it) })
        answer.complete(
            when {
                button == null -> if (all.isEmpty()) JsonPrimitive(true) else all
                all.isEmpty() -> button.answer
                else -> both(button, all)
            }
        )
    }

    private fun both(button: ModDialogButton, values: JsonObject) = buildJsonObject {
        put("button", button.answer)
        put("values", values)
    }

    /** 按列表里的顺序交回去，和点的先后无关 */
    private fun picks(choice: ModDialogField.Choice): JsonElement {
        val chosen = picked(choice.key).map { choice.options[it].answer }
        return if (choice.multiple) JsonArray(chosen) else chosen.firstOrNull() ?: JsonNull
    }

    fun pick(index: Int) {
        dialog.items.getOrNull(index)?.takeUnless(ModDialogItem::heading)?.let { answer.complete(it.answer) }
    }

    fun dismiss() {
        answer.complete(null)
    }

    /** 不同意，以后也别再问 */
    fun mute() {
        answer.complete(MUTED)
    }

    internal suspend fun await(): JsonElement? = answer.await()

    // endregion

    internal companion object {
        val MUTED = JsonPrimitive("never")
        private const val SEARCH_ROWS = 12

        private fun choicesOf(items: List<ModDialogItem>) =
            items.mapIndexed { index, item -> ModChoice(index, item.title, item.detail, item.icon?.shapes().orEmpty(), item.heading) }
    }
}

/** [value] 从 0 到 1，不知道还要多久时为 null */
data class ModWorkStep(val value: Double?, val message: String)

/** 模组正在做的一件事，在屏幕上放到用户取消或者模组做完 */
class ModWork internal constructor(val modName: String, private val progress: ModProgress, private val ui: CoroutineScope) {
    private val cancelled = CompletableDeferred<Unit>()
    val title: String get() = progress.title
    val cancelLabel: String get() = progress.cancel
    val owner: ModLook = progress.owner.look()
    val badge: ModBadge? = progress.icon?.let(ModBadge::of)

    fun observe(onChange: (ModWorkStep) -> Unit): Subscription =
        Subscription(ui.launch { progress.step.collect { onChange(ModWorkStep(it.value?.toDouble(), it.message)) } })

    fun cancel() {
        cancelled.complete(Unit)
    }

    internal suspend fun awaitCancel() = cancelled.await()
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
        fun rounded(setting: ModSetting, value: Double): Double = rounded(value, setting.min, setting.max, setting.step)

        fun rounded(value: Double, min: Double, max: Double, wantedStep: Double): Double {
            val step = if (wantedStep > 0.0) wantedStep else (max - min) / FREE_STEPS
            if (step <= 0.0) return min
            val stepped = min + kotlin.math.round((value - min) / step) * step
            val digits = (kotlin.math.ceil(-kotlin.math.log10(step)).toInt() + 2).coerceIn(0, 12)
            val scale = (1..digits).fold(1.0) { product, _ -> product * 10 }
            return (kotlin.math.round(stepped * scale) / scale).coerceIn(min, max)
        }
    }
}
