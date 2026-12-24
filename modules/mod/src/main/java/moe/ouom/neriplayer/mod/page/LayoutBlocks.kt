package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.manifest.ModIcon

/** 里面还装着别的内容块。换掉里面的一块时，没有变的部分还是原来的对象，画的时候就能跳过 */
sealed interface ModHolderBlock : ModBlock {
    val inside: List<ModBlock>
    fun withInside(change: (List<ModBlock>) -> List<ModBlock>): ModHolderBlock
}

/** 页面最上面的大图和标题。[backdrop] 为空时用封面虚化成背景 */
data class HeroBlock(
    override val key: String,
    val title: String = "",
    val detail: String = "",
    val facts: List<String> = emptyList(),
    val description: String = "",
    val cover: String? = null,
    val backdrop: String? = null,
    val icon: ModIcon? = null,
    val shape: PageCoverShape = PageCoverShape.Square,
    val buttons: List<ModPageButton> = emptyList()
) : ModBlock {
    override val type get() = "hero"
}

/** 一排小圆角按钮。[multiple] 时可以选好几个，交给脚本的是一组值；[wrap] 时一行放不下就换行 */
data class ChipsBlock(
    override val key: String,
    val options: List<ModPageOption> = emptyList(),
    val multiple: Boolean = false,
    val picked: List<JsonPrimitive>? = null,
    val wrap: Boolean = false,
    override val onChange: Long? = null,
    override val sticky: Boolean = false
) : ModValueBlock {
    override val type get() = "chips"
    override val given: JsonElement? get() = picked?.let(::valueOf)
    override val shown: JsonElement get() = valueOf(picked.orEmpty())

    fun isPicked(option: ModPageOption): Boolean = option.value in picked.orEmpty()

    /** 点了一下以后的值。单选的再点一次就取消 */
    fun toggled(option: ModPageOption): JsonElement {
        val before = picked.orEmpty()
        val next = when {
            isPicked(option) -> before - option.value
            multiple -> before + option.value
            else -> listOf(option.value)
        }
        return valueOf(next)
    }

    override fun with(value: JsonElement) = copy(picked = valuesOf(value))

    private fun valueOf(values: List<JsonPrimitive>): JsonElement = if (multiple) JsonArray(values) else values.firstOrNull() ?: JsonNull

    companion object {
        fun valuesOf(value: JsonElement): List<JsonPrimitive> =
            (value as? JsonArray ?: listOf(value)).mapNotNull { (it as? JsonPrimitive)?.takeUnless { one -> one is JsonNull } }.distinct()
    }
}

data class PagerPage(val key: String, val option: ModPageOption, val blocks: List<ModBlock>)

/** 能左右滑的几页，上面是标签。只画正看着的那一页 */
data class PagerBlock(
    override val key: String,
    val pages: List<PagerPage> = emptyList(),
    val value: JsonPrimitive? = null,
    override val onChange: Long? = null,
    override val sticky: Boolean = false
) : ModValueBlock, ModHolderBlock {
    override val type get() = "pager"
    override val given: JsonElement? get() = value
    override val shown: JsonElement? get() = page?.option?.value
    override val inside: List<ModBlock> get() = pages.flatMap(PagerPage::blocks)
    val index: Int get() = pages.indexOfFirst { it.option.value == value }.coerceAtLeast(0)
    val page: PagerPage? get() = pages.getOrNull(index)
    override fun with(value: JsonElement) = copy(value = (value as? JsonPrimitive)?.takeIf { it != JsonNull })

    override fun withInside(change: (List<ModBlock>) -> List<ModBlock>): PagerBlock {
        val next = pages.map { page -> change(page.blocks).let { if (it === page.blocks) page else page.copy(blocks = it) } }
        return if (next.indices.all { next[it] === pages[it] }) this else copy(pages = next)
    }
}

/** 一格一格排开的内容。[columns] 为 0 时按 [minWidth] 算放得下几列 */
data class GridBlock(
    override val key: String, override val inside: List<ModBlock> = emptyList(), val columns: Int = 0, val minWidth: Float = 160f, val gap: Float = 12f
) : ModHolderBlock {
    override val type get() = "grid"

    override fun withInside(change: (List<ModBlock>) -> List<ModBlock>): GridBlock =
        change(inside).let { if (it === inside) this else copy(inside = it) }
}

enum class ChartKind { Line, Area, Donut }

data class ChartSeries(val title: String, val values: List<Float>, val color: PageColor?)

/** [label] 是显示出来的数值，没写时按 [value] 写 */
data class ChartSlice(val title: String, val value: Float, val label: String, val color: PageColor?)

/** 折线、面积和环形图。[labels] 是横轴上的字，[max] 和 [min] 没写时按数据来，[center] 是环形图中间的字 */
data class ChartBlock(
    override val key: String,
    val kind: ChartKind = ChartKind.Line,
    val series: List<ChartSeries> = emptyList(),
    val slices: List<ChartSlice> = emptyList(),
    val labels: List<String> = emptyList(),
    val height: Float = 180f,
    val min: Float? = null,
    val max: Float? = null,
    val unit: String = "",
    val legend: Boolean = true,
    val center: String = ""
) : ModBlock {
    override val type get() = "chart"

    /** 纵轴的范围。数据全一样时也要留出高度，不然画成一条贴边的线 */
    fun range(): ClosedFloatingPointRange<Float> {
        val values = series.flatMap(ChartSeries::values)
        val low = min ?: minOf(values.minOrNull() ?: 0f, 0f)
        val high = max ?: values.maxOrNull() ?: 1f
        return if (high > low) low..high else low..low + 1f
    }

    /** 每一块占整圈的多少 */
    fun shares(): List<Float> {
        val whole = slices.sumOf { it.value.toDouble() }.toFloat()
        return slices.map { if (whole > 0f) it.value / whole else 0f }
    }
}

data class IconBlock(
    override val key: String, val icon: ModIcon? = null, val size: Float = 24f, val color: PageColor? = null, val title: String = "",
    val action: ModPageAction? = null, val box: ViewStyle = ViewStyle.Plain
) : ModBlock {
    override val type get() = "icon"
}

enum class ViewLayout { Column, Row, Stack, Flow }

/** 自由排版的一块。[animate] 时大小、颜色和位置变了会用应用自己的弹簧过渡，不会一下子跳过去。[bleed] 时直到屏幕两边，[scroll] 时横排放不下就能左右滑 */
data class ViewBlock(
    override val key: String,
    val layout: ViewLayout = ViewLayout.Column,
    val style: ViewStyle = ViewStyle.Plain,
    override val inside: List<ModBlock> = emptyList(),
    val action: ModPageAction? = null,
    val longAction: ModPageAction? = null,
    val title: String = "",
    val animate: Boolean = false,
    val bleed: Boolean = false,
    val scroll: Boolean = false
) : ModHolderBlock {
    override val type get() = "view"
    val slides: Boolean get() = scroll && layout == ViewLayout.Row

    override fun withInside(change: (List<ModBlock>) -> List<ModBlock>): ViewBlock =
        change(inside).let { if (it === inside) this else copy(inside = it) }
}
