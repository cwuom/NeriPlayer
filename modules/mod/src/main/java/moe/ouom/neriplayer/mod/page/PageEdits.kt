package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** 一次还没告诉脚本的修改。[base] 是改之前的值，[held] 是脚本做到一半时又送来的旧值，做完了还是它才用 */
class PageEdit internal constructor(
    val key: String, val value: JsonPrimitive, internal val base: JsonPrimitive?, internal val earlier: List<JsonPrimitive>
) {
    internal var running = true
    internal var held: JsonPrimitive? = null
}

/**
 * 用户改过的值
 *
 * 改了马上显示，不等脚本。脚本这时候重画，带来的可能还是改之前的值，先不理它；
 * 脚本给了别的值就听脚本的，没写值的控件一直是用户改成的样子
 */
internal class PageEdits {
    private val edits = HashMap<String, PageEdit>()

    @Synchronized
    fun begin(block: ModValueBlock, value: JsonPrimitive): PageEdit {
        val last = edits[block.key]?.takeIf(PageEdit::running)
        val earlier = last?.let { (it.earlier + it.value).takeLast(MAX_EARLIER) }.orEmpty()
        return PageEdit(block.key, block.with(value).given ?: value, if (last == null) block.shown else last.base, earlier)
            .also { edits[block.key] = it }
    }

    /** 重画出来的一块该显示什么 */
    @Synchronized
    fun kept(block: ModBlock): ModBlock {
        val edit = edits[block.key] ?: return block
        val given = (block as? ModValueBlock)?.given
        val stale = given != null && given != edit.value && edit.running && (given == edit.base || given in edit.earlier)
        if (block is ModValueBlock && (given == null || given == edit.value || stale)) {
            edit.held = given.takeIf { stale }
            return block.with(edit.value)
        }
        edits.remove(block.key)
        return block
    }

    /** 脚本处理完了。返回的值不为空时要换回它，本来什么也没选的换回 [JsonNull] */
    @Synchronized
    fun end(edit: PageEdit, done: Boolean): JsonPrimitive? {
        if (edits[edit.key] !== edit) return null
        edit.running = false
        if (done) return null
        edits.remove(edit.key)
        return edit.base ?: JsonNull
    }

    /** 做完以后过了一会儿脚本也没有再画，说明它不接受这次修改 */
    @Synchronized
    fun refused(edit: PageEdit): JsonPrimitive? = edit.held?.takeIf { edits[edit.key] === edit }?.also { edits.remove(edit.key) }

    @Synchronized
    fun forget(key: String) {
        edits.remove(key)
    }

    private companion object {
        /** 一直在打字时，脚本送来的最多也就晚这么多个字 */
        const val MAX_EARLIER = 32
    }
}
