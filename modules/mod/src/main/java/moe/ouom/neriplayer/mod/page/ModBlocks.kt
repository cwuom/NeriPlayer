package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModPageTarget

/** 点了以后做什么。[open] 由应用直接打开，不用等脚本；[run] 是留在脚本里的函数的编号 */
data class ModPageAction(val run: Long? = null, val open: ModPageTarget? = null)

enum class PageButtonStyle { Tonal, Primary, Outline, Text, Danger }

data class ModPageButton(
    val title: String = "",
    val icon: ModIcon? = null,
    val style: PageButtonStyle = PageButtonStyle.Tonal,
    val enabled: Boolean = true,
    val action: ModPageAction? = null
)

/** 几选一里的一项，[value] 原样交还给脚本 */
data class ModPageOption(val value: JsonPrimitive, val title: String)

/** 还有下一页。[run] 取第 [next] 页，[failed] 时要由用户点重试 */
data class ModPaging(val run: Long, val next: Int = 2, val failed: Boolean = false)

/**
 * 页面上的一块内容
 *
 * [key] 在一页里不重复，内容换过以后同一块还是同一个。[type] 是脚本里写的种类
 */
sealed interface ModBlock {
    val key: String
    val type: String
}

/** 能接着往下翻的列表 */
sealed interface ModPagedBlock : ModBlock {
    val size: Int
    val paging: ModPaging?
}

/** 用户能改的控件。[given] 为空表示脚本没有写值，由应用记着用户改成了什么，[shown] 是这时显示的样子 */
sealed interface ModValueBlock : ModBlock {
    val given: JsonPrimitive?
    val shown: JsonPrimitive? get() = given
    val onChange: Long?
    fun with(value: JsonPrimitive): ModValueBlock
}

data class HeadingBlock(
    override val key: String, val text: String = "", val detail: String = "", val button: ModPageButton? = null
) : ModBlock {
    override val type get() = "heading"
}

enum class PageTextStyle { Body, Title, Caption, Code }

data class TextBlock(
    override val key: String,
    val text: String = "",
    val style: PageTextStyle = PageTextStyle.Body,
    val centered: Boolean = false,
    val selectable: Boolean = false
) : ModBlock {
    override val type get() = "text"
}

enum class PageTone { Info, Success, Warning, Error }

data class NoteBlock(
    override val key: String, val title: String = "", val text: String = "", val tone: PageTone = PageTone.Info, val button: ModPageButton? = null
) : ModBlock {
    override val type get() = "note"
}

/** [ratio] 是宽除以高，图还没下载好时先按它留出位置 */
data class ImageBlock(
    override val key: String, val url: String? = null, val ratio: Float = 16f / 9f, val caption: String = "", val action: ModPageAction? = null
) : ModBlock {
    override val type get() = "image"
}

/** 一行按钮。写成单个 `button` 时 [items] 里只有一个 */
data class ButtonsBlock(
    override val key: String, override val type: String, val items: List<ModPageButton> = emptyList()
) : ModBlock

data class PageRow(
    val key: String,
    val title: String = "",
    val detail: String = "",
    val icon: ModIcon? = null,
    val cover: String? = null,
    val value: String = "",
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val action: ModPageAction? = null
)

data class ListBlock(
    override val key: String, val items: List<PageRow> = emptyList(), override val paging: ModPaging? = null
) : ModPagedBlock {
    override val type get() = "list"
    override val size get() = items.size
}

/** 点一首就从那一首开始放这一组。[action] 不为空时改由脚本处理点击 */
data class SongsBlock(
    override val key: String,
    val items: List<SongItem> = emptyList(),
    val numbered: Boolean = true,
    val action: ModPageAction? = null,
    override val paging: ModPaging? = null
) : ModPagedBlock {
    override val type get() = "songs"
    override val size get() = items.size
}

/** [count] 是歌单里有几首歌 */
data class PageCover(
    val key: String,
    val title: String = "",
    val detail: String = "",
    val count: Int? = null,
    val cover: String? = null,
    val icon: ModIcon? = null,
    val action: ModPageAction? = null
)

enum class PageCoverShape { Square, Round, Wide }

/** 封面排成一行或者一片。`playlists` 也是它，只是点了直接打开歌单 */
data class CoversBlock(
    override val key: String,
    override val type: String,
    val items: List<PageCover> = emptyList(),
    val grid: Boolean = false,
    val shape: PageCoverShape = PageCoverShape.Square,
    override val paging: ModPaging? = null
) : ModPagedBlock {
    override val size get() = items.size
}

data class TabsBlock(
    override val key: String, val options: List<ModPageOption> = emptyList(), val value: JsonPrimitive? = null, override val onChange: Long? = null
) : ModValueBlock {
    override val type get() = "tabs"
    override val given get() = value
    override val shown get() = value ?: options.firstOrNull()?.value
    override fun with(value: JsonPrimitive) = copy(value = value.takeIf { it != JsonNull })
}

enum class PageInputKind { Text, Search, Number, Password, Multiline }

/** [onChange] 在停下来以后才通知，[onSubmit] 是按了键盘上的完成或者搜索。[value] 为空时填了什么都留着 */
data class InputBlock(
    override val key: String,
    override val type: String,
    val kind: PageInputKind = PageInputKind.Text,
    val title: String = "",
    val value: String? = null,
    val placeholder: String = "",
    override val onChange: Long? = null,
    val onSubmit: Long? = null
) : ModValueBlock {
    override val given get() = value?.let(::JsonPrimitive)
    override val shown get() = JsonPrimitive(value.orEmpty())
    override fun with(value: JsonPrimitive) = copy(value = value.contentOrNull)
}

data class SwitchBlock(
    override val key: String,
    val title: String = "",
    val detail: String = "",
    val icon: ModIcon? = null,
    val value: Boolean? = null,
    val enabled: Boolean = true,
    override val onChange: Long? = null
) : ModValueBlock {
    override val type get() = "switch"
    override val given get() = value?.let(::JsonPrimitive)
    override val shown get() = JsonPrimitive(isOn)
    val isOn: Boolean get() = value == true
    override fun with(value: JsonPrimitive) = copy(value = value.booleanOrNull == true)
}

data class SelectBlock(
    override val key: String,
    val title: String = "",
    val detail: String = "",
    val icon: ModIcon? = null,
    val options: List<ModPageOption> = emptyList(),
    val value: JsonPrimitive? = null,
    val enabled: Boolean = true,
    override val onChange: Long? = null
) : ModValueBlock {
    override val type get() = "select"
    override val given get() = value
    override fun with(value: JsonPrimitive) = copy(value = value.takeIf { it != JsonNull })
}

data class SliderBlock(
    override val key: String,
    val title: String = "",
    val detail: String = "",
    val value: Float? = null,
    val min: Float = 0f,
    val max: Float = 1f,
    val step: Float = 0f,
    val unit: String = "",
    val enabled: Boolean = true,
    override val onChange: Long? = null
) : ModValueBlock {
    override val type get() = "slider"
    override val given get() = value?.let(::JsonPrimitive)
    override val shown get() = JsonPrimitive(position)
    val position: Float get() = value ?: min
    override fun with(value: JsonPrimitive) = copy(value = (value.floatOrNull ?: min).coerceIn(min, max))
}

/** [value] 从 0 到 1，为空时表示不知道还要多久 */
data class ProgressBlock(
    override val key: String, val title: String = "", val detail: String = "", val value: Float? = null
) : ModBlock {
    override val type get() = "progress"
}

data class PageStat(val title: String, val value: String, val detail: String, val icon: ModIcon?)

data class StatsBlock(override val key: String, val items: List<PageStat> = emptyList()) : ModBlock {
    override val type get() = "stats"
}

data class PageBar(val title: String, val value: Float, val label: String)

/** 横向的条形图。[max] 是满格的数值，没写时按最大的一条 */
data class BarsBlock(override val key: String, val items: List<PageBar> = emptyList(), val max: Float = 0f) : ModBlock {
    override val type get() = "bars"

    /** 一条占满格的多少 */
    fun fraction(bar: PageBar): Float {
        val full = if (max > 0f) max else items.maxOfOrNull(PageBar::value) ?: 0f
        return if (full > 0f) (bar.value / full).coerceIn(0f, 1f) else 0f
    }
}

data class DividerBlock(override val key: String) : ModBlock {
    override val type get() = "divider"
}

data class SpaceBlock(override val key: String, val size: Float = 16f) : ModBlock {
    override val type get() = "space"
}

data class EmptyBlock(
    override val key: String, val title: String = "", val detail: String = "", val icon: ModIcon? = null, val button: ModPageButton? = null
) : ModBlock {
    override val type get() = "empty"
}
