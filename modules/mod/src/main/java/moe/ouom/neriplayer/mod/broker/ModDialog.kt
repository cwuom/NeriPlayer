package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType

/**
 * 模组弹出的对话框，由应用来画
 *
 * 有 [items] 时是列表，点一项就算回答；有 [fields] 时是表单，写法和清单里的 `@setting` 一样；都没有时只问一句话
 */
@Serializable
data class ModDialog(
    val title: String,
    val message: String = "",
    val items: List<ModDialogItem> = emptyList(),
    val fields: List<ModSetting> = emptyList(),
    val confirm: String = "",
    val cancel: String = ""
) {
    /** 表单刚打开时的内容 */
    fun defaults(): Map<String, JsonPrimitive> = fields.associate { it.key to (it.start() ?: empty(it)) }

    /** 超出范围的数放不进滑块 */
    private fun ModSetting.start(): JsonPrimitive? =
        if (type != ModSettingType.Slider) default else default?.doubleOrNull?.takeIf { it in min..max }?.let { default }

    private fun empty(field: ModSetting): JsonPrimitive = when (field.type) {
        ModSettingType.Switch -> JsonPrimitive(false)
        ModSettingType.Slider -> JsonPrimitive(field.min)
        ModSettingType.Select -> JsonPrimitive(field.options.first().value)
        ModSettingType.Text, ModSettingType.Button -> JsonPrimitive("")
    }

    companion object {
        private const val MAX_TITLE_CHARS = 100
        private const val MAX_MESSAGE_CHARS = 4_000
        private const val MAX_ITEMS = 500
        private const val MAX_FIELDS = 20
        private const val MAX_BUTTON_CHARS = 20
        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

        internal fun read(input: JsonElement): ModDialog {
            val dialog = try {
                json.decodeFromJsonElement<ModDialog>(input)
            } catch (error: SerializationException) {
                throw IOException("invalid dialog: ${error.message.orEmpty().lineSequence().first()}")
            }
            if (dialog.title.isBlank()) throw IOException("a dialog needs a title")
            if (dialog.items.size > MAX_ITEMS || dialog.fields.size > MAX_FIELDS) {
                throw IOException("a dialog holds up to $MAX_ITEMS items or $MAX_FIELDS fields")
            }
            dialog.fields.firstOrNull { it.type == ModSettingType.Button || !ModManifestParser.isValid(it) }
                ?.let { throw IOException("invalid dialog field: ${it.key}") }
            return dialog.copy(
                title = dialog.title.take(MAX_TITLE_CHARS), message = dialog.message.take(MAX_MESSAGE_CHARS),
                // 显示的标题会截短，交还给模组的仍然是它给的原文
                items = dialog.items.map { it.copy(it.title.take(MAX_TITLE_CHARS), it.detail.take(MAX_TITLE_CHARS), it.answer) },
                confirm = dialog.confirm.take(MAX_BUTTON_CHARS), cancel = dialog.cancel.take(MAX_BUTTON_CHARS)
            )
        }
    }
}

/** 点了以后把 [value] 交给模组，没写时交出 [title] */
@Serializable
data class ModDialogItem(val title: String, val detail: String = "", val value: JsonElement? = null) {
    val answer: JsonElement get() = value ?: JsonPrimitive(title)
}
