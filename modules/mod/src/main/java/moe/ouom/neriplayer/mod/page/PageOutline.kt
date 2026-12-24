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

    /** 一块装着一块的也照样说出来，太多时只说前面的 */
    private fun block(block: ModBlock): JsonElement {
        if (block is PagerBlock) return pager(block)
        val lines = lines(block)
        val shown = lines.items.take(MAX_ITEMS).filter(String::isNotBlank)
        return buildJsonObject {
            put("type", block.type)
            if ('#' !in block.key) put("id", block.key)
            lines.text.filter(String::isNotBlank).takeIf(List<String>::isNotEmpty)?.let { put("text", it.joinToString(" · ")) }
            if (shown.isNotEmpty()) put("items", names(shown))
            if (lines.items.size > shown.size) put("count", lines.items.size)
            if (turnsOn(block)) put("more", true)
            if (block is ModHolderBlock) put("blocks", JsonArray(block.inside.take(MAX_ITEMS).map(::block)))
        }
    }

    /** 分页的歌曲不会接着取下一批 */
    private fun turnsOn(block: ModBlock): Boolean = block is ModPagedBlock && block.paging != null && (block as? SongsBlock)?.paged != true

    private fun pager(block: PagerBlock): JsonElement = buildJsonObject {
        put("type", block.type)
        if ('#' !in block.key) put("id", block.key)
        put("items", names(block.pages.map { it.option.title }))
        put("shown", block.page?.option?.title.orEmpty())
        put("blocks", JsonArray(block.page?.blocks.orEmpty().take(MAX_ITEMS).map(::block)))
    }

    private class Lines(val text: List<String>, val items: List<String> = emptyList())

    private fun lines(block: ModBlock): Lines = content(block) ?: control(block) ?: free(block) ?: Lines(emptyList())

    private fun free(block: ModBlock): Lines? = when (block) {
        is HeroBlock -> Lines(listOf(block.title, block.detail) + block.facts + block.description, block.buttons.map(ModPageButton::title))
        is ChipsBlock -> Lines(listOf(block.options.filter(block::isPicked).joinToString(", ", transform = ModPageOption::title)), block.options.map(ModPageOption::title))
        is ChartBlock -> Lines(
            listOf(block.kind.name.lowercase()),
            block.series.map { line(it.title, "${it.values.size} points") } + block.slices.map { line(it.title, it.label.ifEmpty { it.value.toString() }) }
        )
        is IconBlock -> Lines(listOf(block.title.ifEmpty { if (block.icon == null) "no icon" else "" }))
        is ViewBlock -> Lines(listOf(block.title))
        else -> null
    }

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
        is SongsBlock -> Lines(emptyList(), block.reachable.map { line(it.name, it.artist) })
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
        state.actions.mapNotNull { touch("", it) } + state.blocks.everyBlock().flatMap { tapped(it) ?: placed(it) ?: changed(it) }

    private fun touch(id: String, button: ModPageButton?): PageTouch? = button?.action?.let { PageTouch(button.title, id, it) }

    private fun tapped(block: ModBlock): List<PageTouch>? = when (block) {
        is HeadingBlock -> listOfNotNull(block.action?.let { PageTouch(block.text, block.key, it) }, touch(block.key, block.button))
        is NoteBlock -> listOfNotNull(touch(block.key, block.button))
        is EmptyBlock -> listOfNotNull(touch(block.key, block.button))
        is ButtonsBlock -> block.items.mapNotNull { touch(block.key, it) }
        is ListBlock -> block.items.flatMap(::rowTouches)
        is CoversBlock -> block.items.flatMap { cover ->
            listOfNotNull(cover.action?.let { PageTouch(cover.title, cover.key, it) }, touch(cover.key, cover.overlay))
        }
        is SongsBlock -> block.reachable.mapNotNull { song -> block.action?.let { PageTouch(song.name, block.key, it, ModSongs.describe(song)) } }
        else -> null
    }

    private fun rowTouches(row: PageRow): List<PageTouch> =
        listOfNotNull(row.action?.let { PageTouch(row.title, row.key, it) }) +
            (row.buttons + row.menu + listOfNotNull(row.swipe?.start, row.swipe?.end)).mapNotNull { touch(row.key, it) }

    /** 自由排版的一块没有名字时，用里面的第一段文字 */
    private fun placed(block: ModBlock): List<PageTouch>? = when (block) {
        is TextBlock -> block.rich.flatMap(PageParagraph::spans).mapNotNull { span -> span.action?.let { PageTouch(span.text, block.key, it) } }
        is HeroBlock -> block.buttons.mapNotNull { touch(block.key, it) }
        is IconBlock -> listOfNotNull(block.action?.let { PageTouch(block.title, block.key, it) })
        is ImageBlock -> listOfNotNull(block.action?.let { PageTouch(block.caption, block.key, it) })
        is ViewBlock -> listOfNotNull(
            block.action?.let { action ->
                PageTouch(block.title.ifEmpty { block.inside.everyBlock().filterIsInstance<TextBlock>().firstOrNull()?.text.orEmpty() }, block.key, action)
            }
        )
        else -> null
    }

    private fun changed(block: ModBlock): List<PageTouch> = listOfNotNull(
        when (block) {
            is TabsBlock -> change("", block.key, block.onChange, block.shown)
            is InputBlock -> change(block.title, block.key, block.onSubmit ?: block.onChange, JsonPrimitive(block.value.orEmpty()))
            is SwitchBlock -> change(block.title, block.key, block.onChange, JsonPrimitive(!block.isOn))
            is SelectBlock -> change(block.title, block.key, block.onChange, block.value)
            is SliderBlock -> change(block.title, block.key, block.onChange, block.shown)
            is ChipsBlock -> change("", block.key, block.onChange, block.shown)
            is PagerBlock -> change("", block.key, block.onChange, block.shown)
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
