package moe.ouom.neriplayer.mod.dialog

import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.audio.PackedPictures
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.authoring.icon.SvgPath
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.ui.ModColors

/**
 * 核对模组交来的弹窗内容
 *
 * 文字太长会截短，写错的值一律说清楚错在哪里，不悄悄换成别的样子。
 * 图标的名字用到时才读一次 [readGlyphs]，读完不留着
 */
internal class ModDialogReader(private val readGlyphs: () -> List<ModGlyph>) {
    fun dialog(mod: InstalledMod, input: JsonElement): ModDialog = DialogReading(mod, input, readGlyphs).dialog()

    /** 图标的名字、路径或者图层，没写时为空 */
    fun icon(value: JsonElement?): ModIcon? = IconReading(readGlyphs).drawnOrNull(value)

    fun progress(mod: InstalledMod, input: JsonElement): ModProgress = DialogReading(mod, input, readGlyphs).progress()

    /** 接着 [before] 更新：没写的不变，进度写成 null 是不知道还要多久 */
    fun step(before: ModProgressStep, input: JsonElement): ModProgressStep {
        val change = input as? JsonObject ?: throw IOException("progress needs a value or a message")
        return ModProgressStep(
            if ("value" in change) share(change["value"]) else before.value,
            change.words("message", ModProgress.MAX_MESSAGE_CHARS) ?: before.message
        )
    }
}

private class DialogReading(private val mod: InstalledMod, input: JsonElement, readGlyphs: () -> List<ModGlyph>) {
    private val source = input as? JsonObject ?: throw IOException(NO_TITLE)
    private val icons = IconReading(readGlyphs)

    fun dialog(): ModDialog {
        val items = source.list("items").map(::item)
        val fields = source.list("fields").map(::field)
        requireRoom(items, fields)
        return ModDialog(
            title = title(), message = source.words("message", MAX_MESSAGE_CHARS).orEmpty(), items = items, fields = fields,
            confirm = source.words("confirm", MAX_BUTTON_CHARS).orEmpty(), cancel = source.words("cancel", MAX_BUTTON_CHARS).orEmpty(),
            style = style(), icon = icon(source["icon"]), image = source["image"].given()?.let(::image), buttons = buttons(), owner = mod.manifest, page = page()
        )
    }

    /** 内容块由脚本里的一页交出来，所以也要能显示页面 */
    private fun page(): ModPageTarget? {
        val page = (source["page"] as? JsonObject)?.words("page") ?: return null
        if (!mod.isGranted(ModPermission.Page)) throw ModDeniedException(ModPermission.Page, "a dialog with blocks needs the permission ui.page")
        return ModPageTarget(page)
    }

    fun progress() = ModProgress(
        title = title(), icon = icon(source["icon"]), cancel = source.words("cancel", MAX_BUTTON_CHARS).orEmpty(), owner = mod.manifest,
        first = ModProgressStep(share(source["value"]), source.words("message", ModProgress.MAX_MESSAGE_CHARS).orEmpty())
    )

    private fun title(): String = source.words("title", MAX_TITLE_CHARS)?.ifBlank { null } ?: throw IOException(NO_TITLE)

    private fun style(): ModDialogStyle {
        val id = source.words("style") ?: return ModDialogStyle.Box
        return ModDialogStyle.entries.firstOrNull { it.id == id } ?: throw IOException("unknown dialog style: $id. It is dialog or sheet")
    }

    private fun requireRoom(items: List<ModDialogItem>, fields: List<ModDialogField>) {
        val rows = items.size + fields.sumOf { (it as? ModDialogField.Choice)?.options?.size ?: 0 }
        if (rows > MAX_ITEMS || fields.size > MAX_FIELDS) throw IOException("a dialog holds up to $MAX_ITEMS items and $MAX_FIELDS fields")
        val keys = fields.mapNotNull { (it as? ModDialogField.Control)?.setting?.key ?: (it as? ModDialogField.Choice)?.key }
        if (keys.distinct().size != keys.size) throw IOException("two fields of a dialog have the same key")
    }

    private fun buttons(): List<ModDialogButton> {
        val buttons = source.list("buttons").map(::button)
        if (buttons.size > MAX_BUTTONS) throw IOException("a dialog holds up to $MAX_BUTTONS buttons besides the cancel button, use items for more")
        return buttons
    }

    private fun button(value: JsonElement): ModDialogButton {
        val name = value.name("button")
        val danger = when (val tone = (value as JsonObject).words("tone")) {
            null, "normal" -> false
            "danger" -> true
            else -> throw IOException("unknown button tone: $tone. It is normal or danger")
        }
        return ModDialogButton(name.take(MAX_BUTTON_CHARS), value["value"].given() ?: JsonPrimitive(name), danger)
    }

    /** 显示的标题会截短，交还给模组的仍然是它给的原文 */
    private fun item(value: JsonElement): ModDialogItem {
        val name = value.name("item")
        val row = value as JsonObject
        val type = row.words("type")
        if (type != null && type != HEADING) throw IOException("unknown item type: $type. It is heading or left out")
        return ModDialogItem(
            name.take(MAX_TITLE_CHARS), row.words("detail", MAX_TITLE_CHARS).orEmpty(), row["value"].given() ?: JsonPrimitive(name),
            icon = rowIcon(row["icon"]), heading = type == HEADING
        )
    }

    private fun field(value: JsonElement): ModDialogField {
        val field = value as? JsonObject ?: throw IOException("a field of a dialog is an object with key, type and title")
        return when (val type = field.words("type")) {
            HEADING -> ModDialogField.Heading(field.name("heading").take(MAX_TITLE_CHARS))
            "choice" -> choice(field)
            "switch", "select", "slider", "text" -> ModDialogField.Control(control(field))
            else -> throw IOException("unknown field type: $type. It is switch, select, slider, text, choice or heading")
        }
    }

    private fun control(field: JsonObject): ModSetting {
        val setting = try {
            json.decodeFromJsonElement<ModSetting>(field)
        } catch (error: SerializationException) {
            throw IOException("invalid dialog field ${field.words("key")}: ${error.message.orEmpty().lineSequence().first()}")
        }
        if (!ModManifestParser.isValid(setting)) throw IOException("invalid dialog field: ${setting.key}")
        return setting
    }

    private fun choice(field: JsonObject): ModDialogField.Choice {
        val key = field.words("key").orEmpty()
        val title = field.words("title", MAX_TITLE_CHARS).orEmpty()
        if (!ModManifestParser.isValid(ModSetting(key, ModSettingType.Text, title))) throw IOException("invalid dialog field: $key")
        val options = field.list("options").map(::item)
        val selectable = options.count { !it.heading }
        val multiple = field.flag("multiple")
        val min = field.count("min") ?: if (multiple) 0 else 1
        val max = if (multiple) field.count("max") ?: selectable else 1
        if (selectable == 0 || min !in 0..minOf(max, selectable)) {
            throw IOException("the choice $key needs options, and min and max within their number")
        }
        return ModDialogField.Choice(
            key, title, field.words("description", MAX_TITLE_CHARS).orEmpty(), options, multiple, min, max, picked(field, options, multiple, max)
        )
    }

    /** 上次选过的可能已经不在了，找不到的当作没选 */
    private fun picked(field: JsonObject, options: List<ModDialogItem>, multiple: Boolean, max: Int): Set<Int> {
        val wanted = field["default"].given() ?: return emptySet()
        val values = if (multiple) wanted as? JsonArray ?: throw IOException("the default of a choice with multiple is a list") else listOf(wanted)
        return values.map { value -> options.indexOfFirst { !it.heading && it.answer == value } }.filter { it >= 0 }.take(max).toSet()
    }

    private fun image(value: JsonElement): ModDialogImage {
        val image = value as? JsonObject ?: JsonObject(mapOf("url" to value))
        val url = image.words("url") ?: throw IOException("an image needs a url")
        val wide = when (val shape = image.words("shape")) {
            null, "wide" -> true
            "square" -> false
            else -> throw IOException("unknown image shape: $shape. It is wide or square")
        }
        val usable = PackedPictures.addressOf(mod, url) ?: ModSongs.usableCover(mod, JsonObject(mapOf("coverUrl" to JsonPrimitive(url))))
            ?: throw IOException("this image is not on a site the mod may connect to: ${url.take(MAX_TITLE_CHARS)}")
        return ModDialogImage(usable, wide, image.words("description", MAX_TITLE_CHARS).orEmpty())
    }

    private fun icon(value: JsonElement?): ModDialogIcon? {
        val given = value.given() ?: return null
        return if (given == JsonPrimitive(OWN_ICON)) ModDialogIcon.Own else ModDialogIcon.Drawn(icons.drawn(given))
    }

    private fun rowIcon(value: JsonElement?): ModIcon? = icons.drawnOrNull(value)

    private companion object {
        const val NO_TITLE = "a dialog needs a title"
        const val HEADING = "heading"
        const val OWN_ICON = "mod"
        const val MAX_TITLE_CHARS = 100
        const val MAX_MESSAGE_CHARS = 4_000
        const val MAX_ITEMS = 500
        const val MAX_FIELDS = 20
        const val MAX_BUTTONS = 2
        const val MAX_BUTTON_CHARS = 20
    }
}

private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

private class IconReading(readGlyphs: () -> List<ModGlyph>) {
    private val glyphs by lazy(LazyThreadSafetyMode.NONE) { readGlyphs().associateBy(ModGlyph::key) }

    fun drawnOrNull(value: JsonElement?): ModIcon? = value.given()?.let(::drawn)

    /** 应用自带图标的名字、一段路径，或者 `neri.ui.icon` 那样的图层 */
    fun drawn(value: JsonElement): ModIcon {
        val icon = if (value is JsonPrimitive) named(value.content) else try {
            json.decodeFromJsonElement<ModIcon>(value)
        } catch (_: SerializationException) {
            throw IOException("an icon is a name, a path or an object with layers")
        }
        if (icon.layers.size !in 1..ModIcon.MAX_LAYERS || !icon.layers.all(::isDrawable)) throw IOException("an icon of the dialog cannot be drawn")
        return icon
    }

    private fun named(text: String): ModIcon {
        // 路径的第一个指令后面一定是数字，连着两个字母的就是名字
        if (!iconName.matches(text)) return ModIcon(listOf(ModIconLayer(text)))
        val glyph = glyphs[text] ?: throw IOException("unknown icon: $text. The names are in the guide")
        return ModIcon(listOf(ModIconLayer(glyph.outline)))
    }

    private fun isDrawable(layer: ModIconLayer): Boolean =
        layer.path.length <= MAX_PATH_CHARS && SvgPath.parse(layer.path) != null && layer.color.let { it == null || ModColors.parse(it) != null }

    private companion object {
        const val MAX_PATH_CHARS = 4_096
        val iconName = Regex("[A-Za-z]{2}[A-Za-z0-9]*")
    }
}

/** 写成 null 和没写是一回事 */
private fun JsonElement?.given(): JsonElement? = this?.takeUnless { it is JsonNull }

private fun JsonObject.words(name: String, limit: Int = Int.MAX_VALUE): String? = (this[name] as? JsonPrimitive)?.contentOrNull?.take(limit)

private fun JsonElement.name(what: String): String =
    (this as? JsonObject)?.words("title")?.ifBlank { null } ?: throw IOException("every $what of a dialog needs a title")

private fun JsonObject.list(name: String): List<JsonElement> =
    this[name].given()?.let { it as? JsonArray ?: throw IOException("$name of a dialog is a list") }.orEmpty()

private fun JsonObject.flag(name: String): Boolean =
    this[name].given()?.let { (it as? JsonPrimitive)?.booleanOrNull ?: throw IOException("$name is true or false") } ?: false

private fun JsonObject.count(name: String): Int? =
    this[name].given()?.let { (it as? JsonPrimitive)?.intOrNull ?: throw IOException("$name is a whole number") }

/** 几个小数加起来可能比 1 大一点点，不算写错 */
private fun share(value: JsonElement?): Float? {
    val given = value.given() ?: return null
    return (given as? JsonPrimitive)?.floatOrNull?.takeIf { it in 0f..1.001f }?.coerceAtMost(1f)
        ?: throw IOException("progress goes from 0 to 1, or null when it is not known")
}
