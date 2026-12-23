package moe.ouom.neriplayer.ui.screen.mod.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.LocaleList
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import java.util.Locale
import moe.ouom.neriplayer.mod.authoring.script.ScriptChange
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdits

/** 画在代码下面的标记，全部按字符位置或行号给出 */
internal class ModCodeMarks {
    /** 每一处查找结果的起点，从小到大 */
    var matches = IntArray(0)
    var matchLength = 0
    var currentMatch = -1

    /** 成对的括号，没有时为空 */
    var brackets: IntArray? = null

    /** 行号到严重程度，行号从 0 开始 */
    var problems: Map<Int, Int> = emptyMap()
}

/** 左侧带行号的等宽输入框，放在 [ModCodeView] 的滚动容器里使用 */
@SuppressLint("AppCompatCustomView", "ViewConstructor")
internal class ModCodeInput(context: Context, private val sidewaysOffset: () -> Int) : EditText(context) {
    private val density = resources.displayMetrics.density
    private val numbers = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.RIGHT
    }
    private val band = Paint(Paint.ANTI_ALIAS_FLAG)
    private var colors: ModCodeColors? = null
    private var gutter = 0f
    private var columns = 0
    private var windowTop = 0
    private var windowBottom = 0
    val marks = ModCodeMarks()

    /** 正在由程序改动，或者正在撤销，这时不补括号也不加缩进 */
    private var plain = false

    /** 说明文件和网页里的标点就是内容，不补括号，中文标点也不换成英文的 */
    var isCode = true

    /** 改完以后要选中的范围 */
    private var pending: ScriptChange? = null

    // 父类的构造函数就会用到这几个，那时还是空的
    private var ready = false
    var onEdited: (() -> Unit)? = null
    var onCaretMoved: (() -> Unit)? = null

    /** 键盘按键先问外面要不要，例如补全列表打开时的上下键 */
    var onKey: ((KeyEvent) -> Boolean)? = null

    /** 上一次修改留下的光标位置。光标到这里不算用户移动它 */
    private var editedCaret = -1

    var problemLine = NO_LINE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        background = ColorDrawable(Color.TRANSPARENT)
        typeface = Typeface.MONOSPACE
        gravity = Gravity.TOP or Gravity.START
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setCodeSize(DEFAULT_TEXT_SP)
        setLineSpacing(0f, LINE_SPACING)
        // 允许输入中文，只关掉自动更正和联想
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        // 建议输入法先用英文，仍然可以切换到中文
        imeHintLocales = LocaleList(Locale.ENGLISH)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        setHorizontallyScrolling(true)
        // 整份源码放进界面状态会超出系统的大小限制，界面重建时由 ViewModel 保留
        isSaveEnabled = false
        filters = arrayOf(InputFilter { source, start, end, dest, from, to ->
            if (plain || !isCode || end - start != 1) null else completeTyped(dest, from, to, source[start])
        })
        addTextChangedListener(Watcher())
        ready = true
    }

    /** 过滤器只能换掉输入的内容，光标要等改完才能移动；不改内容时系统不再继续，当场就能移 */
    private fun completeTyped(text: CharSequence, from: Int, to: Int, char: Char): CharSequence? {
        val change = ScriptEdits.typed(text, from, to, char) ?: return null
        if (change.text.isEmpty()) setSelection(change.selectionStart) else pending = change
        return change.text
    }

    private inner class Watcher : TextWatcher {
        private var removed: Char? = null

        override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) {
            removed = if (!plain && isCode && count == 1 && after == 0) text[start] else null
        }

        override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) = Unit

        override fun afterTextChanged(text: Editable) {
            val at = selectionStart
            val partner = removed?.takeIf { at >= 0 && ScriptEdits.removesPartner(text, at, it) }
            removed = null
            if (partner != null) return quietly { text.delete(at, at + 1) }
            pending?.let { setSelection(it.selectionStart, it.selectionEnd) }
            pending = null
            problemLine = NO_LINE
            editedCaret = selectionStart
            onEdited?.invoke()
        }
    }

    fun apply(change: ScriptChange) = quietly {
        pending = change
        text.replace(change.from, change.to, change.text)
    }

    /** 改动内容，但不触发自动补括号这类动作 */
    fun quietly(action: () -> Unit) {
        val before = plain
        plain = true
        try {
            action()
        } finally {
            plain = before
        }
    }

    /** 里面的几处改动撤销一次就全部回来。没有接过输入法的输入框不分批，先接一次 */
    fun inOneStep(action: () -> Unit) {
        onCreateInputConnection(EditorInfo())
        beginBatchEdit()
        try {
            action()
        } finally {
            endBatchEdit()
        }
    }

    override fun onTextContextMenuItem(id: Int): Boolean {
        if (id != android.R.id.undo && id != android.R.id.redo) return super.onTextContextMenuItem(id)
        // 撤销会把删掉的内容重新放回来，不能当成用户又输入了一遍
        var done = false
        quietly { done = super.onTextContextMenuItem(id) }
        return done
    }

    override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        if (!ready || (start == editedCaret && start == end)) return
        // 离开过再回到原处，是用户自己移回来的
        editedCaret = -1
        onCaretMoved?.invoke()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = onKey?.invoke(event) == true || super.onKeyDown(keyCode, event)

    fun applyColors(next: ModCodeColors) {
        colors = next
        setTextColor(next.text)
        highlightColor = next.selection
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(textCursorDrawable, textSelectHandle, textSelectHandleLeft, textSelectHandleRight).forEach { it?.setTint(next.cursor) }
        }
        invalidate()
    }

    fun setCodeSize(sp: Float) {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        numbers.textSize = textSize * 0.85f
        gutter = 0f
    }

    /** 内容分批放进来时先按全部行数留好行号的位置。行号变宽会让系统把整份代码重新排版 */
    var expectedLines = 0

    /** 宽度按最长的一行算，不让系统每敲一个字都把全文重新量一遍 */
    fun setColumns(value: Int) {
        if (columns == value) return
        columns = value
        requestLayout()
    }

    /** 只画这个范围里的内容。范围比屏幕大一圈，小幅滚动不需要重画 */
    fun showWindow(top: Int, bottom: Int) {
        val spare = (bottom - top) / 6
        if (top + spare >= windowTop && bottom - spare <= windowBottom) return
        windowTop = top
        windowBottom = bottom
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 行数每多一位，左边就多留一个字符的宽度
        val wanted = numbers.measureText("0".repeat(maxOf(lineCount, expectedLines).toString().length.coerceAtLeast(3))) + 14 * density
        if (wanted != gutter) {
            gutter = wanted
            setPadding((gutter + 10 * density).toInt(), (8 * density).toInt(), (24 * density).toInt(), (40 * density).toInt())
        }
        val across = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec)
        else (paint.measureText("0") * (columns + SPARE_COLUMNS)).toInt() + compoundPaddingLeft + compoundPaddingRight
        // 能横向滚动时，系统每次测量都会把全文重新排版，几千行的脚本按一下回车就要几十毫秒。
        // 排好的结果一直跟着内容更新，有了它就只需要它的高度
        val lines = layout ?: return super.onMeasure(MeasureSpec.makeMeasureSpec(across, MeasureSpec.EXACTLY), heightMeasureSpec)
        val tall = maxOf(lines.height + compoundPaddingTop + compoundPaddingBottom, suggestedMinimumHeight)
        setMeasuredDimension(across, resolveSize(tall, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(0, windowTop, width, windowBottom)
        val palette = colors
        if (palette != null) {
            if (selectionStart == selectionEnd) drawBand(canvas, activeLine(), palette.currentLine)
            if (problemLine != NO_LINE) drawBand(canvas, problemLine, palette.problemLine)
        }
        drawCode(canvas, palette)
        if (palette != null) drawNumbers(canvas, palette)
        canvas.restore()
    }

    /** 横向滚动时代码会移到行号下面，到行号那里就裁掉。它只从 [onDraw] 里调用 */
    @SuppressLint("WrongCall")
    private fun drawCode(canvas: Canvas, palette: ModCodeColors?) {
        canvas.save()
        canvas.clipRect(sidewaysOffset() + gutter + 6 * density, windowTop.toFloat(), width.toFloat(), windowBottom.toFloat())
        if (palette != null) {
            drawMatches(canvas, palette)
            marks.brackets?.forEach { drawBox(canvas, it, 1, palette.bracket) }
        }
        super.onDraw(canvas)
        canvas.restore()
    }

    fun activeLine(): Int = layout?.getLineForOffset(selectionStart.coerceAtLeast(0)) ?: 0

    private fun drawBand(canvas: Canvas, line: Int, color: Int) {
        val lines = layout?.takeIf { line < it.lineCount } ?: return
        band.color = color
        canvas.drawRect(
            0f, (lines.getLineTop(line) + totalPaddingTop).toFloat(), width.toFloat(),
            (lines.getLineBottom(line) + totalPaddingTop).toFloat(), band
        )
    }

    /** 结果可能有几千处，只画看得见的 */
    private fun drawMatches(canvas: Canvas, palette: ModCodeColors) {
        val lines = layout ?: return
        if (marks.matches.isEmpty()) return
        val first = lines.getLineStart(lines.getLineForVertical(windowTop - totalPaddingTop))
        val last = lines.getLineEnd(lines.getLineForVertical(windowBottom - totalPaddingTop))
        var index = marks.matches.binarySearch(first).let { if (it < 0) -it - 1 else it }
        while (index < marks.matches.size && marks.matches[index] < last) {
            drawBox(canvas, marks.matches[index], marks.matchLength, if (index == marks.currentMatch) palette.currentMatch else palette.match)
            index++
        }
    }

    private fun drawBox(canvas: Canvas, start: Int, length: Int, color: Int) {
        val lines = layout?.takeIf { start + length <= text.length } ?: return
        val line = lines.getLineForOffset(start)
        band.color = color
        val top = (lines.getLineTop(line) + totalPaddingTop).toFloat()
        val left = lines.getPrimaryHorizontal(start) + totalPaddingLeft
        val right = lines.getPrimaryHorizontal(start + length) + totalPaddingLeft
        canvas.drawRoundRect(left, top, right, top + lines.getLineBottom(line) - lines.getLineTop(line), 3 * density, 3 * density, band)
    }

    private fun drawNumbers(canvas: Canvas, palette: ModCodeColors) {
        val lines = layout ?: return
        val edge = sidewaysOffset().toFloat()
        val x = edge + gutter - 4 * density
        val active = activeLine()
        for (line in lines.getLineForVertical(windowTop - totalPaddingTop)..lines.getLineForVertical(windowBottom - totalPaddingTop)) {
            val problem = marks.problems[line]?.let { palette.marks[it] }
            if (problem != null) {
                band.color = problem
                val top = (lines.getLineTop(line) + totalPaddingTop).toFloat()
                canvas.drawRect(edge, top, edge + 3 * density, top + lines.getLineBottom(line) - lines.getLineTop(line), band)
            }
            numbers.color = problem ?: if (line == active) palette.text else palette.gutter
            canvas.drawText((line + 1).toString(), x, (lines.getLineBaseline(line) + totalPaddingTop).toFloat(), numbers)
        }
    }

    companion object {
        const val NO_LINE = -1
        const val DEFAULT_TEXT_SP = 13f
        private const val LINE_SPACING = 1.25f
        private const val SPARE_COLUMNS = 8
    }
}
