package moe.ouom.neriplayer.ui.screen.mod.editor

import android.annotation.SuppressLint
import android.content.Context
import android.view.KeyEvent
import android.widget.FrameLayout
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCodePlace
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorSession

/**
 * 最近打开的几个文件各留着自己的编辑框，切回去时内容、位置和撤销记录都在，而且不用重新排版
 *
 * 只有正在看的那个挂在界面上。太多或者太大时丢掉最久没看的，只记住位置，再打开时重新装入
 */
@SuppressLint("ViewConstructor")
internal class ModCodeStack(context: Context, private val page: ModEditorPageState) : FrameLayout(context) {
    /** 最近看过的在最后 */
    private val slots = ArrayList<Slot>()
    private var open: Slot? = null
    private var load = -1
    private var colors: ModCodeColors? = null

    /** 一个文件的编辑框。没有挂在界面上时也可能被改，例如别的文件改了名字，它里面的 import 要跟着变 */
    private inner class Slot(var path: String) : ModCodeEvents {
        val view = ModCodeView(context, this)
        private val isOpen: Boolean get() = open === this

        /** 整份内容刚换过、这里还没来得及重新装入时，改的是已经不要了的那份 */
        override fun onEdited(revision: Int, text: String, caret: Int) = when {
            page.viewModel.session.value?.load != load -> Unit
            isOpen && page.viewModel.files.open == path -> page.onEdited(revision, text, caret)
            else -> page.viewModel.editedAside(path, text)
        }

        override fun onCaretMoved() = whenOpen(page::onCaretMoved)
        override fun onScrolled() = whenOpen(page::onScrolled)
        override fun onAnalysed() = whenOpen(page::onAnalysed)
        override fun onFocusChanged(focused: Boolean) = whenOpen { page.onFocusChanged(focused) }
        override fun onZoomed(by: Float, at: Float) = whenOpen { page.onZoomed(by, at) }
        override fun onKey(event: KeyEvent): Boolean = isOpen && page.onKey(event)

        private fun whenOpen(action: () -> Unit) {
            if (isOpen) action()
        }
    }

    /** 显示 [session] 里的文件，已经是它时什么也不做 */
    fun show(session: ModEditorSession) {
        if (load != session.load) clear()
        load = session.load
        val before = open
        if (before?.path == session.path) return
        val typing = before?.view?.isFocusedHere == true
        before?.let(::remember)
        val kept = slots.firstOrNull { it.path == session.path && !it.view.isLoading }
        slots.removeAll { it.path == session.path }
        val slot = kept ?: Slot(session.path)
        slots += slot
        open = slot
        addView(slot.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        colors?.let(slot.view::applyColors)
        page.attach(slot.view)
        slot.view.wantsFocus = typing
        // 界面重建时 session 还是老样子，之后打的字只在 files 里
        if (kept == null) slot.view.load(page.viewModel.files.content.text(session.path) ?: session.source, placeOf(session.path), isCode = isCode(session.path))
        else page.onReturned(slot.view, typing)
        // 新的先拿到焦点，旧的才拿走，键盘就不会收起来
        before?.let { removeView(it.view) }
        trim()
    }

    /** 可能是刚打开的，也可能还留着。没有编辑框时为空 */
    fun viewOf(path: String): ModCodeView? = slots.firstOrNull { it.path == path && !it.view.isLoading }?.view

    fun isOpen(path: String): Boolean = open?.path == path

    fun move(from: String, to: String) {
        slots.removeAll { it.path == to }
        slots.firstOrNull { it.path == from }?.path = to
    }

    /** 内容换成了别的，或者文件删掉了 */
    fun forget(path: String) {
        slots.removeAll { it.path == path && it !== open }
    }

    fun applyColors(next: ModCodeColors) {
        colors = next
        open?.view?.applyColors(next)
    }

    /** 界面要重建了，记住每个文件的位置 */
    fun release() {
        slots.forEach(::remember)
        open?.let { page.detach(it.view) }
    }

    private fun clear() {
        removeAllViews()
        slots.clear()
        open = null
    }

    private fun remember(slot: Slot) {
        if (!slot.view.isLoading) page.keepPlace(slot.path, slot.view.position)
    }

    private fun placeOf(path: String): ModCodePosition? = page.viewModel.files.place(path)?.let { ModCodePosition(it.caret, it.scroll) }

    private fun trim() {
        while (slots.size > 1 && (slots.size > MAX_VIEWS || slots.sumOf { it.view.length } > MAX_CHARS)) slots.removeAt(0)
    }

    private companion object {
        const val MAX_VIEWS = 6

        /** 排好版的几十万字要占好几兆内存 */
        const val MAX_CHARS = 700_000

        fun isCode(path: String): Boolean = PackPaths.extension(path) !in setOf("md", "txt", "html", "csv", "lrc", "xml", "svg")
    }
}

internal fun ModCodePosition.toPlace() = ModCodePlace(caret, scroll)
