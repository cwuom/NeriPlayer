package moe.ouom.neriplayer.ui.screen.mod.editor

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.text.Selection
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import moe.ouom.neriplayer.mod.authoring.script.ScriptChange
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdit
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdits
import moe.ouom.neriplayer.mod.authoring.script.ScriptGlance
import moe.ouom.neriplayer.mod.authoring.script.ScriptTokens
import moe.ouom.neriplayer.mod.authoring.script.longestLine

/** 编辑框里发生的事 */
internal interface ModCodeEvents {
    /** [caret] 小于 0 表示不是在打字，不需要补全 */
    fun onEdited(revision: Int, text: String, caret: Int)
    fun onCaretMoved()
    fun onScrolled()
    fun onFocusChanged(focused: Boolean)

    /** 分析结果跟上了现在的内容 */
    fun onAnalysed()

    /** 双指缩放结束，字号要乘上 [by]，[at] 是两指中间的高度 */
    fun onZoomed(by: Float, at: Float)

    /** 返回 true 表示已经处理，编辑框不再管它 */
    fun onKey(event: KeyEvent): Boolean
}

/** 界面重建以后回到原来的位置 */
internal class ModCodePosition(val caret: Int, val scroll: Int)

/**
 * 源码编辑框
 *
 * 用系统的 EditText 而不是 Compose 输入框：它改一行只重新排版那一行，几千行的脚本打字也不会卡。
 * 文字、行号和着色都只处理屏幕附近的内容，滚动时再补。分析代码由外面在后台完成，结果通过 [show] 交回来
 */
@SuppressLint("ViewConstructor")
internal class ModCodeView(context: Context, private val events: ModCodeEvents) : ScrollView(context) {
    private val sideways = HorizontalScrollView(context)
    private val input = ModCodeInput(context) { sideways.scrollX }
    private var tokens = ScriptTokens.None
    private var colors: ModCodeColors? = null

    /** 还没全部放进输入框时的完整源码 */
    private var pending: String? = null
    private var afterLoading: (() -> Unit)? = null

    /** 每改一次换一个新的编号，几个编辑框之间也不会重复。分析结果晚到时靠它判断还能不能用 */
    var revision = 0
        private set

    /** [tokens] 对应的那一版 */
    private var shown = -1

    /** 两指缩放时先放大画面，松手才按新的字号排版：几千行代码每一帧都重新排版跟不上手 */
    private var zoom = 1f
    private var pinching = false
    private val pinch = ScaleGestureDetector(context, Pinch()).apply {
        // 双击后拖动是选中文字，不能当成缩放
        isQuickScaleEnabled = false
        isStylusScaleEnabled = false
    }

    /** 已经着好色的字符范围。滚动没有离开它就什么也不用做 */
    private var painted = IntRange.EMPTY

    private var size = 0f

    /** 好几处一起改，全部改完才通知一次 */
    private var changing = false

    /** 装好以后就把焦点拿过来。换文件时键盘开着，不该收起来 */
    var wantsFocus = false

    val isFocusedHere: Boolean get() = input.isFocused
    val source: String get() = pending ?: input.text.toString()
    val length: Int get() = pending?.length ?: input.text.length
    val isLoading: Boolean get() = pending != null
    val position: ModCodePosition get() = ModCodePosition(input.selectionStart.coerceAtLeast(0), scrollY)

    init {
        isFillViewport = true
        sideways.isFillViewport = true
        sideways.isHorizontalScrollBarEnabled = false
        sideways.addView(input, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(sideways, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // 行号固定在左侧，横向滚动时要跟着重画
        sideways.setOnScrollChangeListener { _, _, _, _, _ -> input.invalidate() }
        setOnScrollChangeListener { _, _, _, _, _ ->
            showVisible()
            events.onScrolled()
        }
        input.onKey = events::onKey
        input.setOnFocusChangeListener { _, focused -> events.onFocusChanged(focused) }
        input.onCaretMoved = {
            matchBrackets()
            events.onCaretMoved()
        }
        input.onEdited = { if (pending == null && !changing) reportEdit() }
    }

    private fun reportEdit() {
        input.marks.brackets = null
        events.onEdited(renew(), input.text.toString(), if (input.selectionStart == input.selectionEnd) input.selectionStart else -1)
    }

    private fun renew(): Int = (++revisions).also { revision = it }

    // ---------- 装入 ----------

    /**
     * 先放一屏多一点，其余的每帧放一点
     *
     * 系统给几千行代码排版要半秒左右，一次放进去界面会明显卡住
     */
    fun load(text: String, position: ModCodePosition? = null, isCode: Boolean = true) {
        input.isCode = isCode
        val first = endOfLines(text, 0, FIRST_LINES)
        pending = text
        painted = IntRange.EMPTY
        tokens = ScriptTokens.None
        clearMarks()
        input.expectedLines = text.count { it == '\n' } + 1
        input.setColumns(longestLine(text))
        input.quietly { input.setText(text.substring(0, first)) }
        input.setSelection(0)
        afterLoading = position?.let { { restore(it) } }
        events.onEdited(renew(), text, -1)
        if (first == text.length) finishLoading() else {
            input.isEnabled = false
            postOnAnimation { loadMore(text, first) }
        }
    }

    private fun loadMore(text: String, from: Int) {
        // 装入期间又换了一份源码，由新的那次接着放
        if (pending !== text) return
        val content = input.text
        val editing = content.filters
        // 撤销记录是靠过滤器收集的，装入的内容不算用户的修改
        content.filters = emptyArray()
        val deadline = System.nanoTime() + LOAD_BUDGET_NANOS
        var loaded = from
        do {
            val end = endOfLines(text, loaded, CHUNK_LINES)
            content.append(text, loaded, end)
            loaded = end
        } while (loaded < text.length && System.nanoTime() < deadline)
        content.filters = editing
        if (loaded == text.length) finishLoading() else postOnAnimation { loadMore(text, loaded) }
    }

    private fun finishLoading() {
        pending = null
        input.isEnabled = true
        repaint()
        // 最后一段刚放进来，要等下一次布局才知道每一行在哪里
        afterLoading?.let { post(it) }
        afterLoading = null
        // 接了键盘就能直接打字，不然按下的键会落到界面上的按钮里
        if (wantsFocus || resources.configuration.hasKeyboard()) takeFocus()
        wantsFocus = false
    }

    private fun restore(position: ModCodePosition) {
        input.setSelection(position.caret.coerceAtMost(input.text.length))
        scrollTo(0, position.scroll)
    }

    /** 还在装入时等它完成再做 */
    private fun whenLoaded(action: () -> Unit) {
        if (pending == null) post(action) else afterLoading = action
    }

    // ---------- 修改 ----------

    fun apply(change: ScriptChange) {
        if (pending == null) input.apply(change)
    }

    /** 几处一起改，撤销一次就全部回来。[change] 决定光标停在哪里，[also] 从后往前改，前面的位置不会变 */
    fun applyAll(also: List<ScriptEdit>, change: ScriptChange? = null) {
        if (pending != null) return
        changing = true
        input.inOneStep {
            change?.let(input::apply)
            input.quietly { also.sortedByDescending(ScriptEdit::from).forEach { input.text.replace(it.from, it.to, it.text) } }
        }
        changing = false
        reportEdit()
    }

    /** 用 [ScriptEdits] 里的一个动作处理选中的内容 */
    fun edit(action: (CharSequence, Int, Int) -> ScriptChange?) {
        if (pending != null) return
        val start = minOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0)
        val end = maxOf(input.selectionStart, input.selectionEnd).coerceAtLeast(0)
        action(input.text, start, end)?.let(input::apply)
    }

    /** 和从键盘输入一样，单个括号会自动补上另一半 */
    fun insert(text: String) {
        if (pending != null) return
        val start = input.selectionStart.coerceAtLeast(0)
        val end = input.selectionEnd.coerceAtLeast(0)
        input.text.replace(minOf(start, end), maxOf(start, end), text)
    }

    fun moveCaret(by: Int) = input.setSelection((input.selectionEnd + by).coerceIn(0, input.text.length))

    /** 上下移动时尽量留在原来那一列 */
    fun moveLine(down: Boolean) {
        val layout = input.layout ?: return
        if (down) Selection.moveDown(input.text, layout) else Selection.moveUp(input.text, layout)
        reveal(input.selectionEnd.coerceAtLeast(0))
    }

    /** 选区扩大一圈。刚输入的内容还没分析完时不做，否则会选错 */
    fun widenSelection() = readAnalysed { text, tokens, _ ->
        val start = minOf(input.selectionStart, input.selectionEnd)
        val end = maxOf(input.selectionStart, input.selectionEnd)
        if (start < 0) return@readAnalysed
        val (from, to) = ScriptEdits.widen(text, tokens, start, end)
        input.setSelection(from, to)
    }

    /** 分析结果和现在的内容对得上时才读 */
    fun readAnalysed(read: (CharSequence, ScriptTokens, caret: Int) -> Unit) {
        if (shown == revision && pending == null) read(input.text, tokens, input.selectionEnd.coerceAtLeast(0))
    }

    fun undo() = input.onTextContextMenuItem(android.R.id.undo)

    fun redo() = input.onTextContextMenuItem(android.R.id.redo)

    /** [at] 高度上的那一行换了字号以后还在原处 */
    fun setCodeSize(sp: Float, at: Float = 0f) {
        // 切回来的文件大小没变，不重新排版，也不动滚动的位置
        if (sp == size) return
        size = sp
        val line = input.layout?.takeIf { pending == null }?.getLineForVertical((scrollY + at).toInt())
        input.setCodeSize(sp)
        if (line != null) whenLoaded { input.layout?.takeIf { line < it.lineCount }?.let { scrollTo(0, (it.getLineTop(line) - at).toInt().coerceAtLeast(0)) } }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !pinching) {
            pinching = true
            // 第一根手指可能已经开始滚动或选字
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
        }
        if (!pinching) return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) pinching = false
        return true
    }

    private inner class Pinch : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            sideways.pivotX = detector.focusX
            sideways.pivotY = scrollY + detector.focusY
            return pending == null
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            showZoom((zoom * detector.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM))
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            val by = zoom
            showZoom(1f)
            events.onZoomed(by, detector.focusY)
        }

        private fun showZoom(value: Float) {
            zoom = value
            sideways.scaleX = value
            sideways.scaleY = value
        }
    }

    /** 系统会在输入框得到焦点时把光标挪到末尾，这里放回原处 */
    private fun takeFocus() {
        val start = input.selectionStart.coerceAtLeast(0)
        val end = input.selectionEnd.coerceAtLeast(0)
        if (input.isFocused || !input.requestFocus()) return
        input.setSelection(start, end)
        events.onCaretMoved()
    }

    fun focusCode(showKeyboard: Boolean) {
        takeFocus()
        if (showKeyboard) context.getSystemService(InputMethodManager::class.java)?.showSoftInput(input, 0)
    }

    fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        input.clearFocus()
    }

    // ---------- 标记 ----------

    /** 分析结果。打字比分析快时会收到过期的，直接忽略，新的很快就到 */
    fun show(result: ScriptGlance, of: Int) {
        if (of != revision || of == shown) return
        shown = of
        tokens = result.reading.tokens
        input.setColumns(result.columns)
        repaint()
        matchBrackets()
        events.onAnalysed()
    }

    fun showProblems(lines: Map<Int, Int>) {
        if (input.marks.problems == lines) return
        input.marks.problems = lines
        input.invalidate()
    }

    /** [current] 是正在看的那一处，会滚动到它 */
    fun showMatches(matches: IntArray, length: Int, current: Int) {
        input.marks.matches = matches
        input.marks.matchLength = length
        input.marks.currentMatch = current
        input.invalidate()
        if (current in matches.indices && pending == null) reveal(matches[current], third = true)
    }

    private fun clearMarks() {
        input.problemLine = ModCodeInput.NO_LINE
        input.marks.matches = IntArray(0)
        input.marks.brackets = null
        input.marks.problems = emptyMap()
    }

    private fun matchBrackets() {
        if (shown != revision) return
        val found = if (input.selectionStart != input.selectionEnd) null
        else ScriptEdits.matchingBrackets(input.text, tokens, input.selectionStart)
        if (found.contentEquals(input.marks.brackets)) return
        input.marks.brackets = found
        input.invalidate()
    }

    fun applyColors(next: ModCodeColors) {
        if (colors === next) return
        colors = next
        input.applyColors(next)
        repaint()
    }

    // ---------- 位置 ----------

    /** [line] 从 1 开始，与报错里的行号一致。[isProblem] 时把这一行标红 */
    fun showLine(line: Int, isProblem: Boolean = false) = whenLoaded {
        val layout = input.layout ?: return@whenLoaded
        val index = (line - 1).coerceIn(0, layout.lineCount - 1)
        input.setSelection(layout.getLineStart(index))
        if (isProblem) input.problemLine = index
        takeFocus()
        smoothScrollTo(0, (layout.getLineTop(index) - height / 3).coerceAtLeast(0))
    }

    /** 光标在这个控件里的位置，滚到外面时为空 */
    fun caretBox(): Rect? {
        val layout = input.layout ?: return null
        val caret = input.selectionStart.takeIf { it >= 0 } ?: return null
        val line = layout.getLineForOffset(caret)
        val x = layout.getPrimaryHorizontal(caret).toInt() + input.totalPaddingLeft - sideways.scrollX
        val top = layout.getLineTop(line) + input.totalPaddingTop - scrollY
        return Rect(x, top, x, top + layout.getLineBottom(line) - layout.getLineTop(line)).takeIf { it.bottom > 0 && it.top < height }
    }

    /** 光标在第几行第几列，都从 1 开始。还没排版时只能数换行 */
    fun caretPlace(): Pair<Int, Int> {
        val caret = input.selectionStart.coerceAtLeast(0)
        val layout = input.layout ?: return input.text.substring(0, caret).let { it.count('\n'::equals) + 1 to caret - it.lastIndexOf('\n') }
        val line = input.activeLine()
        return line + 1 to caret - layout.getLineStart(line) + 1
    }

    /** 查找结果是在后台找的，代码刚删掉一截时位置可能已经在末尾之外 */
    private fun reveal(offset: Int, third: Boolean = false) {
        val layout = input.layout ?: return
        val place = offset.coerceIn(0, input.text.length)
        val line = layout.getLineForOffset(place)
        val top = layout.getLineTop(line) + input.totalPaddingTop
        val bottom = top + layout.getLineBottom(line) - layout.getLineTop(line)
        if (top < scrollY || bottom > scrollY + height) {
            scrollTo(0, if (third) (top - height / 3).coerceAtLeast(0) else (bottom + height / 4 - height).coerceAtLeast(0))
        }
        val x = layout.getPrimaryHorizontal(place).toInt() + input.totalPaddingLeft
        if (x < sideways.scrollX + input.totalPaddingLeft || x > sideways.scrollX + sideways.width) {
            sideways.scrollTo((x - sideways.width / 2).coerceAtLeast(0), 0)
        }
    }

    /** 键盘弹出时可见区域变矮，系统只管整个输入框，不管光标还看不看得见 */
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (height < oldHeight && input.isFocused && pending == null) post { reveal(input.selectionStart.coerceAtLeast(0)) }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) showVisible()
    }

    // ---------- 着色 ----------

    private fun repaint() {
        painted = IntRange.EMPTY
        showVisible()
    }

    private fun showVisible() {
        val layout = input.layout ?: return
        input.showWindow(scrollY - height, scrollY + height * 2)
        // 刚改过的内容还没重新分词，位置对不上，等新结果出来再画
        if (shown != revision) return
        val first = layout.getLineStart(layout.getLineForVertical(scrollY))
        val last = layout.getLineEnd(layout.getLineForVertical(scrollY + height))
        if (first >= painted.first && last <= painted.last && !painted.isEmpty()) return
        paint(layout.getLineStart(layout.getLineForVertical(scrollY - height)), layout.getLineEnd(layout.getLineForVertical(scrollY + height * 2)))
    }

    /** 颜色已经正确的不重复设置，每次设置都会让系统重画那一行 */
    private fun paint(from: Int, to: Int) {
        val palette = colors ?: return
        val text = input.text
        val stale = text.getSpans(0, text.length, CodeSpan::class.java).associateByTo(HashMap()) { span ->
            Triple(text.getSpanStart(span), text.getSpanEnd(span), span.foregroundColor)
        }
        var index = tokens.firstAfter(from)
        while (index < tokens.size && tokens.start(index) < to) {
            val start = tokens.start(index)
            val end = tokens.end(index).coerceAtMost(text.length)
            val style = tokens.style(index++)
            if (!style.colored) continue
            val color = palette.styles[style.ordinal]
            if (stale.remove(Triple(start, end, color)) == null && start < end) {
                text.setSpan(CodeSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        stale.values.forEach(text::removeSpan)
        painted = from..to
    }

    private class CodeSpan(color: Int) : ForegroundColorSpan(color)

    private companion object {
        /** 只在主线程上用 */
        var revisions = 0
        const val FIRST_LINES = 120
        const val CHUNK_LINES = 20
        const val LOAD_BUDGET_NANOS = 5_000_000L
        const val MIN_ZOOM = 0.4f
        const val MAX_ZOOM = 3f
    }
}

/** 从 [from] 往后数 [lines] 行的结尾 */
internal fun endOfLines(text: String, from: Int, lines: Int): Int {
    var end = from
    repeat(lines) {
        val next = text.indexOf('\n', end)
        if (next < 0) return text.length
        end = next + 1
    }
    return end
}

/** 接着实体键盘，例如平板键盘或者连到电脑的桌面模式 */
internal fun Configuration.hasKeyboard(): Boolean =
    keyboard == Configuration.KEYBOARD_QWERTY && hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
