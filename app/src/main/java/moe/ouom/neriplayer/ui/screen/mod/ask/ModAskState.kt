package moe.ouom.neriplayer.ui.screen.mod.ask

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModAsk
import moe.ouom.neriplayer.mod.dialog.ModDialogButton
import moe.ouom.neriplayer.mod.dialog.ModDialogField
import moe.ouom.neriplayer.mod.dialog.ModDialogItem
import moe.ouom.neriplayer.mod.manifest.ModSetting

/** 滚动区里的一行。连在一起的几行合成一张卡片，[first] 和 [last] 决定圆角画在哪里 */
internal sealed interface ModAskRow {
    val key: String

    class Heading(override val key: String, val title: String) : ModAskRow

    class Control(val setting: ModSetting, val first: Boolean, val last: Boolean) : ModAskRow {
        override val key get() = "field:${setting.key}"
    }

    /** 一组选项上面的名字、说明和已选数量 */
    class ChoiceTitle(val choice: ModDialogField.Choice) : ModAskRow {
        override val key get() = "title:${choice.key}"
    }

    /** [choice] 为空时点一下就算回答 */
    class Option(
        val choice: ModDialogField.Choice?, val index: Int, val item: ModDialogItem, val first: Boolean, val last: Boolean
    ) : ModAskRow {
        override val key get() = "option:${choice?.key}:$index"
    }
}

/** 一个弹窗里填了什么、选了什么 */
@Stable
internal class ModAskState(val ask: ModAsk, mods: AppMods? = null) {
    val dialog = ask.dialog

    /** 弹窗里的内容块 */
    val page = ModAskPage.of(ask, mods)
    val answers = mutableStateMapOf<String, JsonPrimitive>().apply { putAll(dialog.defaults()) }
    private val picked = mutableStateMapOf<String, Set<Int>>().apply { dialog.choices.forEach { put(it.key, it.picked) } }
    var query by mutableStateOf("")

    /** 点一行就算回答，不需要再确认 */
    val choosing = dialog.items.any { !it.heading }

    /** 一屏放不下的列表才值得搜 */
    val searchable = dialog.items.size + dialog.choices.sumOf { it.options.size } > SEARCH_ROWS

    /** 列表点一行就回答了，除非模组另外写了按钮 */
    val needsButton = !choosing || dialog.buttons.isNotEmpty()

    /** 除了问的那句话还有没有别的 */
    val plain = dialog.items.isEmpty() && dialog.fields.isEmpty() && ask.lines.isEmpty() && dialog.page == null

    /** 每组都选够了才能确认，内容块还没有来的时候没有东西可以交 */
    val complete: Boolean get() = dialog.choices.all { count(it) >= it.min } && (dialog.page == null || blocksReady)

    /** 收着页面状态的界面写进来，按钮才会跟着变 */
    var blocksReady by mutableStateOf(false)

    fun count(choice: ModDialogField.Choice): Int = picked[choice.key].orEmpty().size

    fun isPicked(choice: ModDialogField.Choice, index: Int): Boolean = index in picked[choice.key].orEmpty()

    fun canPick(choice: ModDialogField.Choice, index: Int): Boolean = !choice.multiple || isPicked(choice, index) || count(choice) < choice.max

    fun toggle(choice: ModDialogField.Choice, index: Int) {
        val before = picked[choice.key].orEmpty()
        picked[choice.key] = when {
            !choice.multiple -> setOf(index)
            index in before -> before - index
            else -> before + index
        }
    }

    /** 搜索时只动看得到的那些 */
    fun pickAll(choice: ModDialogField.Choice, indexes: List<Int>, wanted: Boolean) {
        val before = picked[choice.key].orEmpty()
        picked[choice.key] = if (wanted) before + indexes else before - indexes.toSet()
    }

    /** 点了 [button] 时交给模组的内容，默认的确认按钮是 null */
    fun answer(button: ModDialogButton?): JsonElement {
        val values = JsonObject(page?.view?.state?.value?.values().orEmpty() + answers + dialog.choices.associate { it.key to picks(it) })
        return when {
            button == null -> if (values.isEmpty()) JsonPrimitive(true) else values
            values.isEmpty() -> button.answer
            else -> buildJsonObject {
                put("button", button.answer)
                put("values", values)
            }
        }
    }

    /** 按列表里的顺序交回去，和点的先后无关 */
    private fun picks(choice: ModDialogField.Choice): JsonElement {
        val values = picked[choice.key].orEmpty().sorted().map { choice.options[it].answer }
        return if (choice.multiple) JsonArray(values) else values.firstOrNull() ?: JsonNull
    }

    /** 搜索时只留下对得上的选项 */
    fun rows(query: String): List<ModAskRow> {
        val wanted = query.trim()
        if (dialog.items.isNotEmpty()) return options(null, dialog.items, wanted)
        return dialog.fields.flatMapIndexed { index, field ->
            when (field) {
                is ModDialogField.Choice -> options(field, field.options, wanted).let { if (it.isEmpty()) it else listOf(ModAskRow.ChoiceTitle(field)) + it }
                is ModDialogField.Heading -> if (wanted.isEmpty()) listOf(ModAskRow.Heading("heading:$index", field.title)) else emptyList()
                is ModDialogField.Control -> if (wanted.isNotEmpty()) emptyList() else listOf(
                    ModAskRow.Control(
                        field.setting, dialog.fields.getOrNull(index - 1) !is ModDialogField.Control,
                        dialog.fields.getOrNull(index + 1) !is ModDialogField.Control
                    )
                )
            }
        }
    }

    private fun options(choice: ModDialogField.Choice?, items: List<ModDialogItem>, wanted: String): List<ModAskRow> {
        val rows = ArrayList<ModAskRow>()
        var start = 0
        while (start < items.size) {
            val heading = items[start].takeIf(ModDialogItem::heading)
            val body = if (heading == null) start else start + 1
            val end = (body until items.size).firstOrNull { items[it].heading } ?: items.size
            val found = (body until end).filter { items[it].matches(wanted) }
            if (heading != null && (found.isNotEmpty() || wanted.isEmpty())) rows += ModAskRow.Heading("heading:${choice?.key}:$start", heading.title)
            found.forEachIndexed { position, index ->
                rows += ModAskRow.Option(choice, index, items[index], position == 0, position == found.lastIndex)
            }
            start = end
        }
        return rows
    }

    private fun ModDialogItem.matches(wanted: String) = title.contains(wanted, ignoreCase = true) || detail.contains(wanted, ignoreCase = true)

    private companion object {
        const val SEARCH_ROWS = 12
    }
}

@Composable
internal fun rememberModAskState(ask: ModAsk, mods: AppMods? = null): ModAskState =
    remember(ask) { ask.draft as? ModAskState ?: ModAskState(ask, mods).also { ask.draft = it } }
