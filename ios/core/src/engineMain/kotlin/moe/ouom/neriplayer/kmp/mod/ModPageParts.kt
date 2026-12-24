package moe.ouom.neriplayer.kmp.mod

import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.page.BarsBlock
import moe.ouom.neriplayer.mod.page.ButtonsBlock
import moe.ouom.neriplayer.mod.page.ChartBlock
import moe.ouom.neriplayer.mod.page.ChipsBlock
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.DividerBlock
import moe.ouom.neriplayer.mod.page.EmptyBlock
import moe.ouom.neriplayer.mod.page.GridBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.HeroBlock
import moe.ouom.neriplayer.mod.page.IconBlock
import moe.ouom.neriplayer.mod.page.ImageBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.ModHolderBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.ModPageOption
import moe.ouom.neriplayer.mod.page.ModPaging
import moe.ouom.neriplayer.mod.page.NoteBlock
import moe.ouom.neriplayer.mod.page.PageColor
import moe.ouom.neriplayer.mod.page.PageEdges
import moe.ouom.neriplayer.mod.page.PageParagraph
import moe.ouom.neriplayer.mod.page.PageTextLook
import moe.ouom.neriplayer.mod.page.PagerBlock
import moe.ouom.neriplayer.mod.page.PagerPage
import moe.ouom.neriplayer.mod.page.ParagraphKind
import moe.ouom.neriplayer.mod.page.ProgressBlock
import moe.ouom.neriplayer.mod.page.SelectBlock
import moe.ouom.neriplayer.mod.page.SliderBlock
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.SpaceBlock
import moe.ouom.neriplayer.mod.page.StatsBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TabsBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.mod.page.ViewBlock
import moe.ouom.neriplayer.mod.page.ViewLayout
import moe.ouom.neriplayer.mod.page.ViewStyle
import moe.ouom.neriplayer.mod.page.everyBlock

/** 点了以后要做的事，交给 [ModPageSession.act] */
@ConsistentCopyVisibility
data class ModPress internal constructor(internal val action: ModPageAction, internal val value: JsonElement? = null) {
    /** 点了直接到另一页，不经过脚本 */
    val opensPage: Boolean get() = action.open != null
}

enum class ModButtonStyle { TONAL, PRIMARY, OUTLINE, TEXT, DANGER }

data class ModPageKey(val title: String, val shapes: List<ModShape>, val style: ModButtonStyle, val isEnabled: Boolean, val press: ModPress?)

/** 几选一里的一项 */
@ConsistentCopyVisibility
data class ModPageOptionLook internal constructor(val index: Int, val title: String, val shapes: List<ModShape>)

enum class ModMore {
    /** 到底了 */
    NONE,
    /** 翻到底会接着取 */
    READY,
    /** 上次没取到，等用户点重试 */
    FAILED
}

/** 页面上的一块内容，[key] 在一页里不重复。没有变的那一块换算以后还是同一个对象 */
sealed class ModPart {
    abstract val key: String

    /** 滚到顶上就停住，直到下一个这样的把它推走 */
    open val isSticky: Boolean get() = false

    /** [press] 不为空时整行都能点，标题后面带一个箭头 */
    data class Heading(
        override val key: String, val text: String, val detail: String, val button: ModPageKey?, override val isSticky: Boolean, val press: ModPress?
    ) : ModPart()

    /** [rich] 有内容时按它画，[text] 是同样的话去掉了样式 */
    data class Paragraph(
        override val key: String, val text: String, val style: ModTextStyle, val isCentered: Boolean, val isSelectable: Boolean,
        val rich: List<ModPassage>, val look: PageTextLook, val box: ViewStyle
    ) : ModPart()

    data class Note(override val key: String, val title: String, val text: String, val tone: ModTone, val button: ModPageKey?) : ModPart()

    /** [ratio] 是宽除以高，图还没下载好时先按它留出位置 */
    data class Picture(
        override val key: String, val url: String?, val ratio: Double, val caption: String, val press: ModPress?, val box: ViewStyle
    ) : ModPart()

    data class Buttons(override val key: String, val items: List<ModPageKey>) : ModPart()

    data class Rows(override val key: String, val items: List<ModPageRow>, val more: ModMore) : ModPart()

    /**
     * 点一首就从那一首开始放这一组。[action] 不为空时改由脚本处理点击，[rows] 大于 0 时几行一列地横着排。
     * [paged] 大于 0 时四首一页，只露出前面这么多首，和首页的榜单一样
     */
    data class Songs(
        override val key: String, val songs: List<Song>, val isNumbered: Boolean, internal val action: ModPageAction?, val more: ModMore, val rows: Int,
        val paged: Int
    ) : ModPart() {
        val isHandledByMod: Boolean get() = action != null
    }

    /** [rows] 是横着排时有几行 */
    data class Covers(
        override val key: String, val items: List<ModPageCover>, val isGrid: Boolean, val shape: ModCoverShape, val more: ModMore, val rows: Int
    ) : ModPart()

    data class Tabs(override val key: String, val options: List<ModPageOptionLook>, val selected: Int, override val isSticky: Boolean) : ModPart()

    /** 一排小圆角按钮，[wraps] 时一行放不下就换行 */
    data class Chips(
        override val key: String, val options: List<ModPageOptionLook>, val picked: List<Int>, val wraps: Boolean, override val isSticky: Boolean
    ) : ModPart()

    /** 几页内容，只给出正看着的那一页 */
    data class Pager(
        override val key: String, val options: List<ModPageOptionLook>, val selected: Int, val parts: List<ModPart>, override val isSticky: Boolean
    ) : ModPart()

    /** 页面最上面的大图和标题。[backdrop] 为空时用封面虚化成背景 */
    data class Hero(
        override val key: String, val title: String, val detail: String, val facts: List<String>, val description: String, val cover: String?,
        val backdrop: String?, val shapes: List<ModShape>, val shape: ModCoverShape, val buttons: List<ModPageKey>
    ) : ModPart() {
        val face: ModLook get() = ModLook(initialOf(title), hueOfId(title), shapes)
    }

    /** 一格一格排开的内容。[columns] 为 0 时按 [minWidth] 算放得下几列 */
    data class Grid(override val key: String, val parts: List<ModPart>, val columns: Int, val minWidth: Double, val gap: Double) : ModPart()

    /** [low] 和 [high] 是纵轴的范围，[shares] 是环形图每一块占整圈的多少 */
    data class Chart(override val key: String, val look: ChartBlock, val low: Double, val high: Double, val shares: List<Double>) : ModPart()

    data class Icon(
        override val key: String, val shapes: List<ModShape>, val size: Double, val color: PageColor?, val title: String, val press: ModPress?,
        val box: ViewStyle
    ) : ModPart()

    /** 自由排版的一块。[bleeds] 时直到屏幕两边。[slidingEdges] 不为空时是左右能滑的一排，它是头尾和上下留的空，不在 [style] 里 */
    data class Box(
        override val key: String, val layout: ViewLayout, val style: ViewStyle, val parts: List<ModPart>, val press: ModPress?, val longPress: ModPress?,
        val title: String, val isAnimated: Boolean, val bleeds: Boolean, val slidingEdges: PageEdges?
    ) : ModPart()

    data class Input(
        override val key: String, val kind: ModInputKind, val title: String, val text: String, val placeholder: String
    ) : ModPart()

    data class Toggle(
        override val key: String, val title: String, val detail: String, val shapes: List<ModShape>, val isOn: Boolean, val isEnabled: Boolean
    ) : ModPart()

    /** [selected] 是第几项，都没选时是 -1 */
    data class Select(
        override val key: String, val title: String, val detail: String, val shapes: List<ModShape>, val options: List<ModPageOptionLook>, val selected: Int,
        val isEnabled: Boolean
    ) : ModPart()

    data class Slider(
        override val key: String, val title: String, val detail: String, val value: Double, val min: Double, val max: Double, val step: Double,
        val unit: String, val isEnabled: Boolean
    ) : ModPart()

    /** [value] 从 0 到 1，不知道还要多久时为 null */
    data class Progress(override val key: String, val title: String, val detail: String, val value: Double?) : ModPart()

    data class Stats(override val key: String, val items: List<ModPageStat>) : ModPart()

    data class Bars(override val key: String, val items: List<ModPageBar>) : ModPart()

    data class Divider(override val key: String) : ModPart()

    data class Space(override val key: String, val height: Double) : ModPart()

    data class Empty(override val key: String, val title: String, val detail: String, val shapes: List<ModShape>, val button: ModPageKey?) : ModPart()
}

enum class ModTextStyle { BODY, TITLE, CAPTION, CODE }

enum class ModTone { INFO, SUCCESS, WARNING, ERROR }

enum class ModCoverShape { SQUARE, ROUND, WIDE }

enum class ModInputKind { TEXT, SEARCH, NUMBER, PASSWORD, MULTILINE }

/** 一段文字，由几截样子不同的拼起来。[level] 是标题的级别或者列表缩进了几层，[marker] 是列表前面的圆点或者序号 */
data class ModPassage(val kind: ParagraphKind, val level: Int, val marker: String, val spans: List<ModSpan>)

/** [size] 为 0 时跟着整段走。[url] 是网页，打开以前要把完整地址给用户看 */
data class ModSpan(
    val text: String, val isBold: Boolean, val isItalic: Boolean, val isUnderlined: Boolean, val isStruck: Boolean, val isCode: Boolean, val color: PageColor?,
    val size: Double, val url: String?, val press: ModPress?
)

/** [buttons] 直接露在右边，[menu] 收在三个点里，往旁边滑能做的也在里面 */
data class ModPageRow(
    val key: String, val title: String, val detail: String, val shapes: List<ModShape>, val cover: String?, val value: String, val isDangerous: Boolean,
    val isEnabled: Boolean, val press: ModPress?, val menu: List<ModPageKey>, val buttons: List<ModPageKey>
) {
    /** 封面没有载入时垫在下面的 */
    val face: ModLook get() = ModLook(initialOf(title), hueOfId(key), shapes)
}

/** [count] 是歌单里有几首歌，不知道时是 0。[badge] 是封面角上的小字，[overlay] 是盖在封面上单独点的按钮 */
data class ModPageCover(
    val key: String, val title: String, val detail: String, val count: Int, val cover: String?, val shapes: List<ModShape>, val press: ModPress?,
    val badge: String, val overlay: ModPageKey?
) {
    val face: ModLook get() = ModLook(initialOf(title), hueOfId(key), shapes)
}

data class ModPageStat(val index: Int, val title: String, val value: String, val detail: String, val shapes: List<ModShape>)

/** [fraction] 是一条占满格的多少 */
data class ModPageBar(val index: Int, val title: String, val label: String, val fraction: Double)

/** 把脚本给的内容换成界面要的样子。没有变的块不重新换算，几千行的列表旁边有个进度条在走时也不费事 */
internal class ModPartMaker(private val songs: SongBridge) {
    private var before = emptyMap<String, Pair<ModBlock, ModPart>>()
    private var made = HashMap<String, Pair<ModBlock, ModPart>>()

    suspend fun parts(blocks: List<ModBlock>): List<ModPart> {
        made = HashMap()
        return inside(blocks).also { before = made }
    }

    /** 编号在一页里不重复，装在哪一层都一样认 */
    private suspend fun inside(blocks: List<ModBlock>): List<ModPart> = blocks.map { block ->
        val known = before[block.key]?.takeIf { it.first === block }
        // 整个沿用时，里面的下次还要认得
        if (known != null && block is ModHolderBlock) block.inside.everyBlock().forEach { one -> before[one.key]?.let { made[one.key] = it } }
        val part = known?.second ?: part(block)
        made[block.key] = block to part
        part
    }

    private suspend fun part(block: ModBlock): ModPart = when (block) {
        is HeadingBlock -> ModPart.Heading(block.key, block.text, block.detail, block.button?.let(::button), block.sticky, block.action?.let(::ModPress))
        is TextBlock -> ModPart.Paragraph(
            block.key, block.text, ModTextStyle.entries[block.style.ordinal], block.centered, block.selectable, block.rich.map(::passage), block.look, block.box
        )
        is NoteBlock -> ModPart.Note(block.key, block.title, block.text, ModTone.entries[block.tone.ordinal], block.button?.let(::button))
        is ImageBlock -> ModPart.Picture(block.key, block.url, block.ratio.toDouble(), block.caption, block.action?.let(::ModPress), block.box)
        is ButtonsBlock -> ModPart.Buttons(block.key, block.items.map(::button))
        is ListBlock -> ModPart.Rows(block.key, rows(block), more(block.paging))
        is SongsBlock -> ModPart.Songs(
            block.key, songs.songs(block.items), block.numbered, block.action, more(block.paging), block.rows, if (block.paged) block.reachable.size else 0
        )
        is CoversBlock -> ModPart.Covers(block.key, covers(block), block.grid, ModCoverShape.entries[block.shape.ordinal], more(block.paging), block.rows)
        is TabsBlock -> ModPart.Tabs(block.key, options(block.options), selected(block.options, block.shown), block.sticky)
        is InputBlock -> ModPart.Input(block.key, ModInputKind.entries[block.kind.ordinal], block.title, block.value.orEmpty(), block.placeholder)
        is SwitchBlock -> ModPart.Toggle(block.key, block.title, block.detail, shapes(block.icon), block.isOn, block.enabled)
        is SelectBlock -> ModPart.Select(
            block.key, block.title, block.detail, shapes(block.icon), options(block.options), selected(block.options, block.shown), block.enabled
        )
        is SliderBlock -> ModPart.Slider(
            block.key, block.title, block.detail, block.position.toDouble(), block.min.toDouble(), block.max.toDouble(), block.step.toDouble(), block.unit,
            block.enabled
        )
        is ProgressBlock -> ModPart.Progress(block.key, block.title, block.detail, block.value?.toDouble())
        is StatsBlock -> ModPart.Stats(block.key, block.items.mapIndexed { index, it -> ModPageStat(index, it.title, it.value, it.detail, shapes(it.icon)) })
        is BarsBlock -> ModPart.Bars(block.key, block.items.mapIndexed { index, it -> ModPageBar(index, it.title, it.label, block.fraction(it).toDouble()) })
        is DividerBlock -> ModPart.Divider(block.key)
        is SpaceBlock -> ModPart.Space(block.key, block.size.toDouble())
        is EmptyBlock -> ModPart.Empty(block.key, block.title, block.detail, shapes(block.icon), block.button?.let(::button))
        is HeroBlock -> hero(block)
        is ChipsBlock -> ModPart.Chips(
            block.key, options(block.options), block.options.indices.filter { block.isPicked(block.options[it]) }, block.wrap, block.sticky
        )
        is PagerBlock -> ModPart.Pager(block.key, options(block.pages.map(PagerPage::option)), block.index, inside(block.page?.blocks.orEmpty()), block.sticky)
        is GridBlock -> ModPart.Grid(block.key, inside(block.inside), block.columns, block.minWidth.toDouble(), block.gap.toDouble())
        is ChartBlock -> block.range().let {
            ModPart.Chart(block.key, block, it.start.toDouble(), it.endInclusive.toDouble(), block.shares().map(Float::toDouble))
        }
        is IconBlock -> ModPart.Icon(block.key, shapes(block.icon), block.size.toDouble(), block.color, block.title, block.action?.let(::ModPress), block.box)
        is ViewBlock -> ModPart.Box(
            block.key, block.layout, if (block.slides) block.style.copy(padding = PageEdges.Zero) else block.style, inside(block.inside),
            block.action?.let(::ModPress), block.longAction?.let(::ModPress), block.title,
            block.animate, block.bleed, block.style.padding.takeIf { block.slides }
        )
    }

    private fun hero(block: HeroBlock) = ModPart.Hero(
        block.key, block.title, block.detail, block.facts, block.description, block.cover, block.backdrop, shapes(block.icon),
        ModCoverShape.entries[block.shape.ordinal], block.buttons.map(::button)
    )

    private fun passage(paragraph: PageParagraph) = ModPassage(paragraph.kind, paragraph.level, paragraph.marker, paragraph.spans.map {
        ModSpan(it.text, it.bold, it.italic, it.underline, it.strike, it.code, it.color, it.size?.toDouble() ?: 0.0, it.url, it.action?.let(::ModPress))
    })

    fun button(button: ModPageButton) =
        ModPageKey(button.title, shapes(button.icon), ModButtonStyle.entries[button.style.ordinal], button.enabled, button.action?.let(::ModPress))

    private fun rows(block: ListBlock) = block.items.map {
        val swipes = listOfNotNull(it.swipe?.start, it.swipe?.end)
        ModPageRow(
            it.key, it.title, it.detail, shapes(it.icon), it.cover, it.value, it.danger, it.enabled, it.action?.let(::ModPress), (swipes + it.menu).map(::button),
            it.buttons.map(::button)
        )
    }

    private fun covers(block: CoversBlock) =
        block.items.map {
            ModPageCover(it.key, it.title, it.detail, it.count ?: 0, it.cover, shapes(it.icon), it.action?.let(::ModPress), it.badge, it.overlay?.let(::button))
        }

    private fun shapes(icon: ModIcon?): List<ModShape> = icon?.shapes().orEmpty()

    private fun options(options: List<ModPageOption>) = options.mapIndexed { index, option -> ModPageOptionLook(index, option.title, shapes(option.icon)) }

    private fun selected(options: List<ModPageOption>, value: JsonElement?) = options.indexOfFirst { it.value == value }

    private fun more(paging: ModPaging?): ModMore = when {
        paging == null -> ModMore.NONE
        paging.failed -> ModMore.FAILED
        else -> ModMore.READY
    }
}
