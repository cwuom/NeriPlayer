package moe.ouom.neriplayer.kmp.mod

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.page.BarsBlock
import moe.ouom.neriplayer.mod.page.ButtonsBlock
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.DividerBlock
import moe.ouom.neriplayer.mod.page.EmptyBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.ImageBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.ModPageOption
import moe.ouom.neriplayer.mod.page.ModPaging
import moe.ouom.neriplayer.mod.page.NoteBlock
import moe.ouom.neriplayer.mod.page.ProgressBlock
import moe.ouom.neriplayer.mod.page.SelectBlock
import moe.ouom.neriplayer.mod.page.SliderBlock
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.SpaceBlock
import moe.ouom.neriplayer.mod.page.StatsBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TabsBlock
import moe.ouom.neriplayer.mod.page.TextBlock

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
data class ModPageOptionLook internal constructor(val index: Int, val title: String)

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

    data class Heading(override val key: String, val text: String, val detail: String, val button: ModPageKey?) : ModPart()

    data class Paragraph(
        override val key: String, val text: String, val style: ModTextStyle, val isCentered: Boolean, val isSelectable: Boolean
    ) : ModPart()

    data class Note(override val key: String, val title: String, val text: String, val tone: ModTone, val button: ModPageKey?) : ModPart()

    /** [ratio] 是宽除以高，图还没下载好时先按它留出位置 */
    data class Picture(override val key: String, val url: String?, val ratio: Double, val caption: String, val press: ModPress?) : ModPart()

    data class Buttons(override val key: String, val items: List<ModPageKey>) : ModPart()

    data class Rows(override val key: String, val items: List<ModPageRow>, val more: ModMore) : ModPart()

    /** 点一首就从那一首开始放这一组。[press] 不为空时改由脚本处理点击 */
    data class Songs(override val key: String, val songs: List<Song>, val isNumbered: Boolean, internal val action: ModPageAction?, val more: ModMore) : ModPart() {
        val isHandledByMod: Boolean get() = action != null
    }

    data class Covers(override val key: String, val items: List<ModPageCover>, val isGrid: Boolean, val shape: ModCoverShape, val more: ModMore) : ModPart()

    data class Tabs(override val key: String, val options: List<ModPageOptionLook>, val selected: Int) : ModPart()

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

data class ModPageRow(
    val key: String, val title: String, val detail: String, val shapes: List<ModShape>, val cover: String?, val value: String, val isDangerous: Boolean,
    val isEnabled: Boolean, val press: ModPress?
) {
    /** 封面没有载入时垫在下面的 */
    val face: ModLook get() = ModLook(initialOf(title), hueOfId(key), shapes)
}

/** [count] 是歌单里有几首歌，不知道时是 0 */
data class ModPageCover(
    val key: String, val title: String, val detail: String, val count: Int, val cover: String?, val shapes: List<ModShape>, val press: ModPress?
) {
    val face: ModLook get() = ModLook(initialOf(title), hueOfId(key), shapes)
}

data class ModPageStat(val index: Int, val title: String, val value: String, val detail: String, val shapes: List<ModShape>)

/** [fraction] 是一条占满格的多少 */
data class ModPageBar(val index: Int, val title: String, val label: String, val fraction: Double)

/** 把脚本给的内容换成界面要的样子。没有变的块不重新换算，几千行的列表旁边有个进度条在走时也不费事 */
internal class ModPartMaker(private val songs: SongBridge) {
    private var made = emptyMap<String, Pair<ModBlock, ModPart>>()

    suspend fun parts(blocks: List<ModBlock>): List<ModPart> {
        val before = made
        made = blocks.associate { block -> block.key to (before[block.key]?.takeIf { it.first === block } ?: (block to part(block))) }
        return made.values.map { it.second }
    }

    private suspend fun part(block: ModBlock): ModPart = when (block) {
        is HeadingBlock -> ModPart.Heading(block.key, block.text, block.detail, block.button?.let(::button))
        is TextBlock -> ModPart.Paragraph(block.key, block.text, ModTextStyle.entries[block.style.ordinal], block.centered, block.selectable)
        is NoteBlock -> ModPart.Note(block.key, block.title, block.text, ModTone.entries[block.tone.ordinal], block.button?.let(::button))
        is ImageBlock -> ModPart.Picture(block.key, block.url, block.ratio.toDouble(), block.caption, block.action?.let(::ModPress))
        is ButtonsBlock -> ModPart.Buttons(block.key, block.items.map(::button))
        is ListBlock -> ModPart.Rows(block.key, rows(block), more(block.paging))
        is SongsBlock -> ModPart.Songs(block.key, songs.songs(block.items), block.numbered, block.action, more(block.paging))
        is CoversBlock -> ModPart.Covers(block.key, covers(block), block.grid, ModCoverShape.entries[block.shape.ordinal], more(block.paging))
        is TabsBlock -> ModPart.Tabs(block.key, options(block.options), selected(block.options, block.shown))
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
    }

    fun button(button: ModPageButton) =
        ModPageKey(button.title, shapes(button.icon), ModButtonStyle.entries[button.style.ordinal], button.enabled, button.action?.let(::ModPress))

    private fun rows(block: ListBlock) = block.items.map {
        ModPageRow(it.key, it.title, it.detail, shapes(it.icon), it.cover, it.value, it.danger, it.enabled, it.action?.let(::ModPress))
    }

    private fun covers(block: CoversBlock) =
        block.items.map { ModPageCover(it.key, it.title, it.detail, it.count ?: 0, it.cover, shapes(it.icon), it.action?.let(::ModPress)) }

    private fun shapes(icon: ModIcon?): List<ModShape> = icon?.shapes().orEmpty()

    private fun options(options: List<ModPageOption>) = options.mapIndexed { index, option -> ModPageOptionLook(index, option.title) }

    private fun selected(options: List<ModPageOption>, value: JsonPrimitive?) = options.indexOfFirst { it.value == value }

    private fun more(paging: ModPaging?): ModMore = when {
        paging == null -> ModMore.NONE
        paging.failed -> ModMore.FAILED
        else -> ModMore.READY
    }
}
