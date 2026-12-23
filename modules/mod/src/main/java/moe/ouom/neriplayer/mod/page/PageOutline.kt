package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.manifest.ModPageTarget

/** 页面上能碰的一处。[name] 是它的文字，[id] 是所在内容块的编号，[value] 是没有指定时交给脚本的值，[control] 表示它是能改的控件 */
internal class PageTouch(
    val name: String, val id: String, val action: ModPageAction, val value: JsonElement? = null, val control: Boolean = false
)

/**
 * 用文字说出一个页面画出来是什么样
 *
 * 试运行和 AI 工具看不到屏幕，靠它知道哪些内容真的显示了、哪些地方点得到
 */
internal object PageOutline {
    private const val MAX_ITEMS = 20

    fun describe(state: ModPageState): JsonObject = buildJsonObject {
        put("title", state.title)
        if (state.actions.isNotEmpty()) put("actions", names(state.actions.map(ModPageButton::title)))
        put("blocks", JsonArray(state.blocks.map(::block)))
        touches(state).map(PageTouch::name).filter(String::isNotEmpty).distinct().takeIf(List<String>::isNotEmpty)?.let { put("tap", names(it)) }
    }

    private fun block(block: ModBlock): JsonElement {
        val lines = lines(block)
        val shown = lines.items.take(MAX_ITEMS).filter(String::isNotBlank)
        return buildJsonObject {
            put("type", block.type)
            if ('#' !in block.key) put("id", block.key)
            lines.text.filter(String::isNotBlank).takeIf(List<String>::isNotEmpty)?.let { put("text", it.joinToString(" · ")) }
            if (shown.isNotEmpty()) put("items", names(shown))
            if (lines.items.size > shown.size) put("count", lines.items.size)
            if ((block as? ModPagedBlock)?.paging != null) put("more", true)
        }
    }

    private class Lines(val text: List<String>, val items: List<String> = emptyList())

    private fun lines(block: ModBlock): Lines = content(block) ?: control(block) ?: Lines(emptyList())

    private fun content(block: ModBlock): Lines? = when (block) {
        is HeadingBlock -> Lines(listOf(block.text, block.detail))
        is TextBlock -> Lines(listOf(block.text))
        is NoteBlock -> Lines(listOf(block.title, block.text))
        is ImageBlock -> Lines(listOf(block.url ?: "no picture", block.caption))
        is EmptyBlock -> Lines(listOf(block.title, block.detail))
        is ProgressBlock -> Lines(listOf(block.title, block.detail, block.value?.toString().orEmpty()))
        else -> null
    }

    private fun control(block: ModBlock): Lines? = when (block) {
        is ButtonsBlock -> Lines(emptyList(), block.items.map(ModPageButton::title))
        is TabsBlock -> Lines(listOf(block.shown?.content.orEmpty()), block.options.map(ModPageOption::title))
        is InputBlock -> Lines(listOf(block.title, block.value.orEmpty()))
        is SwitchBlock -> Lines(listOf(block.title, block.isOn.toString()))
        is SelectBlock -> Lines(listOf(block.title, block.value?.content.orEmpty()), block.options.map(ModPageOption::title))
        is SliderBlock -> Lines(listOf(block.title, "${block.position}${block.unit}"))
        else -> listed(block)
    }

    private fun listed(block: ModBlock): Lines? = when (block) {
        is ListBlock -> Lines(emptyList(), block.items.map { line(it.title, it.detail, it.value) })
        is SongsBlock -> Lines(emptyList(), block.items.map { line(it.name, it.artist) })
        is CoversBlock -> Lines(emptyList(), block.items.map { line(it.title, it.detail) })
        is StatsBlock -> Lines(emptyList(), block.items.map { line(it.title, it.value, it.detail) })
        is BarsBlock -> Lines(emptyList(), block.items.map { line(it.title, it.label.ifEmpty { it.value.toString() }) })
        else -> null
    }

    private fun line(vararg parts: String): String = parts.filter(String::isNotBlank).joinToString(" · ")

    private fun names(values: List<String>) = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }

    /** 按文字或者内容块的编号找到能碰的那一处 */
    fun find(state: ModPageState, name: String): PageTouch? = touches(state).let { all -> all.firstOrNull { it.name == name } ?: all.firstOrNull { it.id == name } }

    private fun touches(state: ModPageState): List<PageTouch> =
        state.actions.mapNotNull { touch("", it) } + state.blocks.flatMap { tapped(it) ?: changed(it) }

    private fun touch(id: String, button: ModPageButton?): PageTouch? = button?.action?.let { PageTouch(button.title, id, it) }

    private fun tapped(block: ModBlock): List<PageTouch>? = when (block) {
        is HeadingBlock -> listOfNotNull(touch(block.key, block.button))
        is NoteBlock -> listOfNotNull(touch(block.key, block.button))
        is EmptyBlock -> listOfNotNull(touch(block.key, block.button))
        is ButtonsBlock -> block.items.mapNotNull { touch(block.key, it) }
        is ListBlock -> block.items.mapNotNull { row -> row.action?.let { PageTouch(row.title, row.key, it) } }
        is CoversBlock -> block.items.mapNotNull { cover -> cover.action?.let { PageTouch(cover.title, cover.key, it) } }
        is SongsBlock -> block.items.mapNotNull { song -> block.action?.let { PageTouch(song.name, block.key, it, ModSongs.describe(song)) } }
        else -> null
    }

    private fun changed(block: ModBlock): List<PageTouch> = listOfNotNull(
        when (block) {
            is TabsBlock -> change("", block.key, block.onChange, block.shown)
            is InputBlock -> change(block.title, block.key, block.onSubmit ?: block.onChange, JsonPrimitive(block.value.orEmpty()))
            is SwitchBlock -> change(block.title, block.key, block.onChange, JsonPrimitive(!block.isOn))
            is SelectBlock -> change(block.title, block.key, block.onChange, block.value)
            is SliderBlock -> change(block.title, block.key, block.onChange, block.shown)
            else -> null
        }
    )

    private fun change(name: String, id: String, run: Long?, value: JsonElement?): PageTouch? =
        run?.let { PageTouch(name, id, ModPageAction(it), value ?: JsonPrimitive(""), control = true) }

    /** 点了会由应用打开什么 */
    fun describe(target: ModPageTarget): JsonObject = buildJsonObject {
        target.playlist?.let { put("playlist", it) }
        target.album?.let { put("album", it) }
        target.artist?.let { put("artist", it) }
        if (!target.isNative) {
            put("page", target.page)
            put("params", target.params)
        }
    }
}
