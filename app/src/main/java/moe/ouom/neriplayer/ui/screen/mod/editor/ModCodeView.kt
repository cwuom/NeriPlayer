package moe.ouom.neriplayer.ui.screen.mod.editor

import android.annotation.SuppressLint
import android.content.Context
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ModCodeColors(
    val text: Int, val gutter: Int, val currentLine: Int, val problemLine: Int, val selection: Int, val cursor: Int, val styles: IntArray
)

/**
 * 源码编辑框
 *
 * 用系统的 EditText 而不是 Compose 输入框：它改一行只重新排版那一行，几千行的脚本打字也不会卡。
 * 文字、行号和着色都只处理屏幕附近的内容，滚动时再补
 */
@SuppressLint("ViewConstructor")
internal class ModCodeView(context: Context, private val scope: CoroutineScope, onEdited: () -> Unit) : ScrollView(context) {
    private val sideways = HorizontalScrollView(context)
    private val input = ModCodeInput(context) { sideways.scrollX }
    private var tokens = ModCodeTokens.None
    private var scanning: Job? = null
    private var colors: ModCodeColors? = null

    /** 还没全部放进输入框时的完整源码 */
    private var pending: String? = null
    private var waitingProblem: Int? = null

    /** 已经着好色的字符范围。滚动没有离开它就什么也不用做 */
    private var painted = IntRange.EMPTY

    val source: String get() = pending ?: input.text.toString()

    init {
        isFillViewport = true
        sideways.isFillViewport = true
        sideways.isHorizontalScrollBarEnabled = false
        sideways.addView(input, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(sideways, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // 行号固定在左侧，横向滚动时要跟着重画
        sideways.setOnScrollChangeListener { _, _, _, _, _ -> input.invalidate() }
        setOnScrollChangeListener { _, _, _, _, _ -> showVisible() }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable) {
                if (pending != null) return
                input.problemLine = ModCodeInput.NO_LINE
                rescan()
                onEdited()
            }
        })
    }

    /**
     * 先放一屏多一点，其余的每帧放一点
     *
     * 系统给几千行代码排版要半秒左右，一次放进去界面会明显卡住
     */
    fun load(text: String) {
        val shown = endOfLines(text, 0, FIRST_LINES)
        pending = text
        input.problemLine = ModCodeInput.NO_LINE
        input.expectedLines = text.count { it == '\n' } + 1
        input.setColumns(longestLine(text))
        input.setText(text.substring(0, shown))
        input.setSelection(0)
        rescan()
        if (shown == text.length) finishLoading() else {
            input.isEnabled = false
            postOnAnimation { loadMore(text, shown) }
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
        waitingProblem?.let(::showProblem)
        waitingProblem = null
    }

    fun applyColors(next: ModCodeColors) {
        if (colors === next) return
        colors = next
        input.applyColors(next)
        repaint()
    }

    fun insert(text: String) {
        if (pending != null) return
        val start = input.selectionStart.coerceAtLeast(0)
        val end = input.selectionEnd.coerceAtLeast(0)
        input.text.replace(minOf(start, end), maxOf(start, end), text)
    }

    fun undo() = input.onTextContextMenuItem(android.R.id.undo)

    fun redo() = input.onTextContextMenuItem(android.R.id.redo)

    /** [line] 从 1 开始，与报错里的行号一致 */
    fun showProblem(line: Int) {
        if (pending == null) post { scrollToProblem(line) } else waitingProblem = line
    }

    private fun scrollToProblem(line: Int) {
        val layout = input.layout ?: return
        val index = (line - 1).coerceIn(0, layout.lineCount - 1)
        input.problemLine = index
        input.setSelection(layout.getLineStart(index))
        smoothScrollTo(0, (layout.getLineTop(index) - height / 3).coerceAtLeast(0))
    }

    private fun rescan() {
        scanning?.cancel()
        scanning = scope.launch {
            delay(SCAN_DELAY_MILLIS)
            val snapshot = source
            val (found, columns) = withContext(Dispatchers.Default) { ModCodeScanner(snapshot).scan() to longestLine(snapshot) }
            tokens = found
            input.setColumns(columns)
            repaint()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) showVisible()
    }

    private fun repaint() {
        painted = IntRange.EMPTY
        showVisible()
    }

    private fun showVisible() {
        val layout = input.layout ?: return
        input.showWindow(scrollY - height, scrollY + height * 2)
        // 刚改过的内容还没重新分词，位置对不上，等新结果出来再画
        if (scanning?.isActive == true && painted != IntRange.EMPTY) return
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
            val color = palette.styles[tokens.style(index).ordinal]
            if (stale.remove(Triple(start, end, color)) == null && start < end) {
                text.setSpan(CodeSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            index++
        }
        stale.values.forEach(text::removeSpan)
        painted = from..to
    }

    private class CodeSpan(color: Int) : ForegroundColorSpan(color)

    private companion object {
        const val SCAN_DELAY_MILLIS = 60L
        const val FIRST_LINES = 120
        const val CHUNK_LINES = 20
        const val LOAD_BUDGET_NANOS = 5_000_000L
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

/** 最长一行占多少个半角字符的宽度，汉字按两个算 */
internal fun longestLine(text: String): Int {
    var longest = 0
    var current = 0
    for (char in text) when {
        char == '\n' -> {
            longest = maxOf(longest, current)
            current = 0
        }
        char.code < FIRST_WIDE_CHAR -> current += 1
        else -> current += 2
    }
    return maxOf(longest, current)
}

private const val FIRST_WIDE_CHAR = 0x1100
