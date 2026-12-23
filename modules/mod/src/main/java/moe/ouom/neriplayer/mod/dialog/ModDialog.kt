package moe.ouom.neriplayer.mod.dialog

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType

/**
 * 模组弹出的对话框，由应用来画
 *
 * 有 [items] 时是列表，点一项就算回答；有 [fields] 时是表单；都没有时只问一句话。
 * [buttons] 换掉确认按钮，关闭按钮始终都在。[owner] 是谁弹的，界面上一直看得到。
 * [page] 不为空时中间画的是那一页的内容，写了编号的控件填了什么就是回答
 */
data class ModDialog(
    val title: String,
    val message: String = "",
    val items: List<ModDialogItem> = emptyList(),
    val fields: List<ModDialogField> = emptyList(),
    val confirm: String = "",
    val cancel: String = "",
    val style: ModDialogStyle = ModDialogStyle.Box,
    val icon: ModDialogIcon? = null,
    val image: ModDialogImage? = null,
    val buttons: List<ModDialogButton> = emptyList(),
    val owner: ModManifest? = null,
    val page: ModPageTarget? = null
) {
    val settings: List<ModSetting> get() = fields.filterIsInstance<ModDialogField.Control>().map(ModDialogField.Control::setting)
    val choices: List<ModDialogField.Choice> get() = fields.filterIsInstance<ModDialogField.Choice>()

    /** 表单刚打开时的内容 */
    fun defaults(): Map<String, JsonPrimitive> = settings.associate { it.key to (it.start() ?: empty(it)) }

    /** 超出范围的数放不进滑块 */
    private fun ModSetting.start(): JsonPrimitive? =
        if (type != ModSettingType.Slider) default else default?.doubleOrNull?.takeIf { it in min..max }?.let { default }

    private fun empty(field: ModSetting): JsonPrimitive = when (field.type) {
        ModSettingType.Switch -> JsonPrimitive(false)
        ModSettingType.Slider -> JsonPrimitive(field.min)
        ModSettingType.Select -> JsonPrimitive(field.options.first().value)
        ModSettingType.Text, ModSettingType.Button -> JsonPrimitive("")
    }
}

enum class ModDialogStyle(internal val id: String) {
    /** 屏幕中间的弹窗 */
    Box("dialog"),

    /** 从底部升起的面板 */
    Sheet("sheet")
}

/** 列表里的一行。点了以后把 [value] 交给模组，没写时交出 [title]。[heading] 是分组的小标题，点不了 */
data class ModDialogItem(
    val title: String, val detail: String = "", val value: JsonElement? = null, val icon: ModIcon? = null, val heading: Boolean = false
) {
    val answer: JsonElement get() = value ?: JsonPrimitive(title)
}

/** 表单里的一项 */
sealed interface ModDialogField {
    /** 开关、滑块、文本框这些，写法和清单里的 `@setting` 一样 */
    data class Control(val setting: ModSetting) : ModDialogField

    data class Heading(val title: String) : ModDialogField

    /** 从 [options] 里挑，挑的数量要在 [min] 和 [max] 之间才能确认。[picked] 是一打开就选中的那几行 */
    data class Choice(
        val key: String, val title: String, val description: String, val options: List<ModDialogItem>,
        val multiple: Boolean, val min: Int, val max: Int, val picked: Set<Int>
    ) : ModDialogField
}

sealed interface ModDialogIcon {
    /** 模组自己的图标 */
    data object Own : ModDialogIcon

    data class Drawn(val icon: ModIcon) : ModDialogIcon
}

/** [url] 已经核对过，并且记着是哪个模组要看的。[wide] 是横幅，否则是方形 */
data class ModDialogImage(val url: String, val wide: Boolean = true, val description: String = "")

/** [danger] 用警示色 */
data class ModDialogButton(val title: String, val answer: JsonElement, val danger: Boolean = false)
