package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 自由排版和图文混排的几种内容块。大小、次数都有上限，写得再离谱也只是难看，不会把界面卡住 */
internal fun layoutKinds(): Map<String, BlockKind<*>> = mapOf(
    "hero" to BlockKind({ HeroBlock(it) }) { old, new -> hero(old, new) },
    "chips" to BlockKind({ ChipsBlock(it) }) { old, new ->
        old.copy(
            options = options(new, old.options), multiple = new.flag("multiple", old.multiple), wrap = new.flag("wrap", old.wrap),
            picked = new.read("value", old.picked, null, ::pickedOf), onChange = new.handler("onChange", old.onChange),
            sticky = new.flag("sticky", old.sticky)
        )
    },
    "pager" to BlockKind({ PagerBlock(it) }) { old, new ->
        old.copy(
            pages = new.list("pages")?.let { pages(old.key, it) } ?: old.pages, value = new.primitive("value", old.value),
            onChange = new.handler("onChange", old.onChange), sticky = new.flag("sticky", old.sticky)
        )
    },
    "grid" to BlockKind({ GridBlock(it) }) { old, new ->
        old.copy(
            inside = new["items"]?.let { inside(old.key, it) } ?: old.inside,
            columns = new.number("columns", old.columns.toFloat()).toInt().coerceIn(0, MAX_COLUMNS),
            minWidth = new.number("minWidth", old.minWidth, MIN_CELL).coerceIn(48f, MAX_SIDE), gap = new.number("gap", old.gap).coerceIn(0f, MAX_EDGE)
        )
    },
    "chart" to BlockKind({ ChartBlock(it) }) { old, new -> chart(old, new) },
    "icon" to BlockKind({ IconBlock(it) }) { old, new ->
        old.copy(
            icon = icon(new, old.icon), size = new.number("size", old.size, DEFAULT_ICON).coerceIn(8f, 240f), color = colorIn(new, "color", old.color),
            title = new.text("title", old.title), action = action(new, old.action), box = style(new, old.box)
        )
    },
    "view" to BlockKind({ ViewBlock(it) }) { old, new ->
        old.copy(
            layout = new.choice("layout", old.layout, ViewLayout.entries), style = style(new, old.style),
            inside = new["items"]?.let { inside(old.key, it) } ?: old.inside, action = action(new, old.action), longAction = longAction(new, old.longAction),
            title = new.text("title", old.title), animate = new.flag("animate", old.animate), bleed = new.flag("bleed", old.bleed),
            scroll = new.flag("scroll", old.scroll)
        )
    }
)

private fun pickedOf(value: JsonElement): List<JsonPrimitive>? = if (value is JsonNull) null else ChipsBlock.valuesOf(value).take(MAX_PAGES)

private fun BlockReader.hero(old: HeroBlock, new: BlockFields): HeroBlock = old.copy(
    title = new.text("title", old.title), detail = new.text("detail", old.detail), facts = new.texts("facts", old.facts, MAX_FACTS),
    description = new.text("description", old.description, BlockFields.LONG_CHARS),
    cover = if (new.has("coverUrl")) picture(new["coverUrl"]) else old.cover, backdrop = if (new.has("backdropUrl")) picture(new["backdropUrl"]) else old.backdrop,
    icon = icon(new, old.icon), shape = new.choice("shape", old.shape, PageCoverShape.entries), buttons = buttons(new, old.buttons, MAX_HERO_BUTTONS, "buttons")
)

/** 标签的编号就是它的值，没写时按顺序补 */
private suspend fun BlockReader.pages(holder: String, values: List<JsonObject>): List<PagerPage> {
    if (values.size > MAX_PAGES) warn("a pager holds up to $MAX_PAGES pages")
    return values.take(MAX_PAGES).mapIndexed { index, value ->
        val fields = BlockFields(value)
        val id = fields.primitive("id", null) ?: JsonPrimitive(index.toString())
        val key = "$holder/${id.content}"
        val blocks = value["blocks"]?.let { inside(key, it) }.orEmpty()
        PagerPage(key, ModPageOption(id, fields.text("title", id.content), icon(fields, null)), blocks)
    }.distinctBy { it.option.value }
}

private fun BlockReader.chart(old: ChartBlock, new: BlockFields): ChartBlock = old.copy(
    kind = new.choice("kind", old.kind, ChartKind.entries),
    series = new.items("series")?.take(MAX_SERIES)?.map { ChartSeries(it.text("title", ""), numbers(it["values"]), color(it["color"])) } ?: old.series,
    slices = new.items("items")?.take(MAX_SLICES)?.map {
        ChartSlice(it.text("title", ""), it.number("value", 0f).coerceAtLeast(0f), it.text("label", ""), color(it["color"]))
    } ?: old.slices,
    labels = new.texts("labels", old.labels, MAX_POINTS), height = new.number("height", old.height, DEFAULT_CHART).coerceIn(80f, 480f),
    min = new.position("min", old.min), max = new.position("max", old.max), unit = new.text("unit", old.unit, MAX_UNIT),
    legend = new.flag("legend", old.legend, empty = true), center = new.text("center", old.center)
)

/** 缺的点补成 0，横轴才对得上 */
private fun numbers(value: JsonElement?): List<Float> = (value as? JsonArray).orEmpty().take(MAX_POINTS).map { BlockFields.finite(it) ?: 0f }

internal fun BlockReader.textBlock(old: TextBlock, new: BlockFields): TextBlock {
    val markdown = new.flag("markdown", old.markdown)
    val text = new.text("text", old.text, BlockFields.LONG_CHARS)
    val rich = when {
        new.has("spans") -> new.items("spans").orEmpty().take(MAX_SPANS).map(::span).takeIf(List<PageSpan>::isNotEmpty)?.let { listOf(PageParagraph(it)) }.orEmpty()
        markdown && (new.has("text") || new.has("markdown")) -> MarkdownText.parse(text)
        new.has("text") || !markdown && new.has("markdown") -> emptyList()
        else -> old.rich
    }
    return old.copy(
        text = if (new.has("spans") && rich.isNotEmpty()) rich.first().text else text, style = textStyle(new, old.style),
        centered = new.flag("centered", old.centered), selectable = new.flag("selectable", old.selectable), markdown = markdown, rich = rich,
        look = look(new, old.look), box = style(new, old.box)
    )
}

/** `style` 写成一个名字时是文字的样子，写成对象时是这一块的大小和底色，里面的 `text` 才是文字的样子 */
private fun textStyle(fields: BlockFields, old: PageTextStyle): PageTextStyle =
    if (fields["style"] is JsonObject) BlockFields(fields["style"] as JsonObject).choice("text", old, PageTextStyle.entries)
    else fields.choice("style", old, PageTextStyle.entries)

private fun BlockReader.look(new: BlockFields, old: PageTextLook) = PageTextLook(
    size = new.position("size", old.size)?.coerceIn(8f, 96f), weight = new.position("weight", old.weight?.toFloat())?.toInt()?.coerceIn(100, 900),
    color = colorIn(new, "color", old.color),
    align = new.read("align", old.align, null) { named<PageTextAlign>(it) }, lines = new.number("lines", old.lines.toFloat()).toInt().coerceIn(0, 200)
)

private fun BlockReader.span(fields: BlockFields) = PageSpan(
    text = fields.text("text", fields.text("title", ""), BlockFields.LONG_CHARS), bold = fields.flag("bold", false), italic = fields.flag("italic", false),
    underline = fields.flag("underline", false), strike = fields.flag("strike", false), code = fields.flag("code", false),
    color = color(fields["color"]), size = fields.position("size", null)?.coerceIn(8f, 96f), url = fields.web("url"), action = action(fields, null)
)

private fun BlockReader.colorIn(fields: BlockFields, name: String, old: PageColor?): PageColor? = if (fields.has(name)) color(fields[name]) else old

/** 只换写了的那几项，所以 `update('box', { style: { alpha: 0 } })` 不会把别的样子清掉。写成 null 时全部回到原样 */
internal fun BlockReader.style(fields: BlockFields, old: ViewStyle): ViewStyle {
    if (!fields.has("style")) return old
    val given = fields["style"] as? JsonObject ?: return if (fields["style"] is JsonNull) ViewStyle.Plain else old
    val new = BlockFields(given)
    val offset = new.read("offset", listOf(old.offsetX, old.offsetY), listOf(0f, 0f)) { value -> numbersOf(value, 2) }
    return ViewStyle(
        padding = new.read("padding", old.padding, PageEdges.Zero, ::edges), gap = new.number("gap", old.gap).coerceIn(0f, MAX_EDGE),
        align = new.choice("align", old.align, ViewAlign.entries), justify = new.choice("justify", old.justify, ViewJustify.entries),
        width = new.read("width", old.width, null, ::size), height = new.read("height", old.height, null, ::size),
        weight = new.position("weight", old.weight)?.coerceIn(0.01f, 100f), ratio = new.position("ratio", old.ratio)?.coerceIn(0.1f, 10f),
        color = colorIn(new, "color", old.color), gradient = new.read("gradient", old.gradient, null) { gradient(it) },
        border = new.read("border", old.border, null) { border(it) }, corners = new.read("corner", old.corners, emptyList(), ::corners),
        shadow = new.number("shadow", old.shadow).coerceIn(0f, 32f), alpha = new.number("alpha", old.alpha, 1f).coerceIn(0f, 1f),
        rotate = new.number("rotate", old.rotate).coerceIn(-MAX_TURN, MAX_TURN), scale = new.number("scale", old.scale, 1f).coerceIn(0f, 4f),
        offsetX = offset[0].coerceIn(-MAX_SIDE, MAX_SIDE), offsetY = offset[1].coerceIn(-MAX_SIDE, MAX_SIDE), blur = new.number("blur", old.blur).coerceIn(0f, MAX_BLUR)
    )
}

private inline fun <reified E : Enum<E>> named(value: JsonElement): E? =
    enumValues<E>().firstOrNull { it.name.equals((value as? JsonPrimitive)?.contentOrNull, ignoreCase = true) }

private fun numbersOf(value: JsonElement, count: Int): List<Float>? =
    (value as? JsonArray)?.takeIf { it.size == count }?.map { BlockFields.finite(it) ?: return null }

/** 一个数是四边都一样，两个数是上下和左右，四个数从上面起顺时针，和网页里的写法一样 */
private fun edges(value: JsonElement): PageEdges? {
    if (value is JsonObject) return BlockFields(value).let { side ->
        fun of(name: String, both: String) = side.number(name, side.number(both, 0f)).coerceIn(0f, MAX_EDGE)
        PageEdges(of("left", "horizontal"), of("top", "vertical"), of("right", "horizontal"), of("bottom", "vertical"))
    }
    val sides = (BlockFields.finite(value)?.let { listOf(it, it, it, it) } ?: numbersOf(value, 2)?.let { (v, h) -> listOf(v, h, v, h) } ?: numbersOf(value, 4))
        ?.map { it.coerceIn(0f, MAX_EDGE) } ?: return null
    return PageEdges(sides[3], sides[0], sides[1], sides[2])
}

/** 数字是固定的大小，`'fill'` 占满，`'50%'` 占一半，`'wrap'` 由内容决定 */
private fun size(value: JsonElement): ViewSize? {
    BlockFields.finite(value)?.let { return ViewSize(dp = it.coerceIn(0f, MAX_SIDE)) }
    val text = (value as? JsonPrimitive)?.contentOrNull ?: return null
    if (text == "fill") return ViewSize(part = 1f)
    return text.takeIf { it.endsWith('%') }?.dropLast(1)?.toFloatOrNull()?.takeIf(Float::isFinite)?.let { ViewSize(part = (it / 100f).coerceIn(0f, 1f)) }
}

private fun corners(value: JsonElement): List<Float>? {
    if ((value as? JsonPrimitive)?.contentOrNull == "full") return List(4) { ViewStyle.FULL_CORNER }
    val corners = BlockFields.finite(value)?.let { one -> List(4) { one } } ?: numbersOf(value, 4) ?: return null
    return corners.map { it.coerceIn(0f, ViewStyle.FULL_CORNER) }
}

/** `['primary', 'tertiary']` 或者 `{ colors, angle }` */
private fun BlockReader.gradient(value: JsonElement): PageGradient? {
    val fields = value as? JsonObject
    val colors = (value as? JsonArray ?: fields?.get("colors") as? JsonArray).orEmpty().take(MAX_GRADIENT).mapNotNull { color(it) }
    return if (colors.size < 2) null else PageGradient(colors, fields?.let { BlockFields(it).number("angle", 90f, 90f) } ?: 90f)
}

private fun BlockReader.border(value: JsonElement): PageBorder? {
    BlockFields.finite(value)?.let { width -> return PageBorder(width.coerceIn(0f, MAX_BORDER), PageColor(role = "outlineVariant")) }
    val fields = BlockFields(value as? JsonObject ?: return null)
    return PageBorder(fields.number("width", 1f, 1f).coerceIn(0f, MAX_BORDER), color(fields["color"]) ?: PageColor(role = "outlineVariant"))
}

private const val MAX_FACTS = 8
private const val MAX_HERO_BUTTONS = 6
private const val MAX_PAGES = 20
private const val MAX_COLUMNS = 8
private const val MIN_CELL = 160f
private const val DEFAULT_ICON = 24f
private const val DEFAULT_CHART = 180f
private const val MAX_SERIES = 6
private const val MAX_SLICES = 24
private const val MAX_POINTS = 400
private const val MAX_UNIT = 16
private const val MAX_SPANS = 200
private const val MAX_GRADIENT = 6
private const val MAX_BORDER = 16f
private const val MAX_EDGE = 200f
private const val MAX_SIDE = 2_000f
private const val MAX_TURN = 3_600f
private const val MAX_BLUR = 64f
