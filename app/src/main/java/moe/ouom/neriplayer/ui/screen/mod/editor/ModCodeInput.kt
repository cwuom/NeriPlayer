package moe.ouom.neriplayer.ui.screen.mod.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText

/** 左侧带行号的等宽输入框，放在 [ModCodeView] 的滚动容器里使用 */
@SuppressLint("AppCompatCustomView", "ViewConstructor")
internal class ModCodeInput(context: Context, private val sidewaysOffset: () -> Int) : EditText(context) {
    private val density = resources.displayMetrics.density
    private val numbers = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.RIGHT
    }
    private val band = Paint()
    private var colors: ModCodeColors? = null
    private var gutter = 0f
    private var columns = 0
    private var windowTop = 0
    private var windowBottom = 0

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
        setTextSize(TypedValue.COMPLEX_UNIT_SP, TEXT_SP)
        setLineSpacing(0f, LINE_SPACING)
        numbers.textSize = textSize * 0.85f
        // 允许输入中文，只关掉自动更正和联想
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        setHorizontallyScrolling(true)
        // 整份源码放进界面状态会超出系统的大小限制，界面重建时由 ViewModel 保留
        isSaveEnabled = false
        filters = arrayOf(InputFilter { source, start, end, dest, at, _ ->
            if (end - start == 1 && source[start] == '\n') "\n" + indentAfter(dest, at) else null
        })
    }

    fun applyColors(next: ModCodeColors) {
        colors = next
        setTextColor(next.text)
        highlightColor = next.selection
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(textCursorDrawable, textSelectHandle, textSelectHandleLeft, textSelectHandleRight).forEach { it?.setTint(next.cursor) }
        }
        invalidate()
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
        val wanted = numbers.measureText("0".repeat(maxOf(lineCount, expectedLines).toString().length.coerceAtLeast(3))) + 12 * density
        if (wanted != gutter) {
            gutter = wanted
            setPadding((gutter + 10 * density).toInt(), (8 * density).toInt(), (24 * density).toInt(), (40 * density).toInt())
        }
        val spec = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) widthMeasureSpec else {
            val content = paint.measureText("0") * (columns + SPARE_COLUMNS)
            MeasureSpec.makeMeasureSpec(content.toInt() + compoundPaddingLeft + compoundPaddingRight, MeasureSpec.EXACTLY)
        }
        super.onMeasure(spec, heightMeasureSpec)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(0, windowTop, width, windowBottom)
        val palette = colors
        if (palette != null) {
            if (selectionStart == selectionEnd) drawBand(canvas, activeLine(), palette.currentLine)
            if (problemLine != NO_LINE) drawBand(canvas, problemLine, palette.problemLine)
        }
        super.onDraw(canvas)
        if (palette != null) drawNumbers(canvas, palette)
        canvas.restore()
    }

    private fun activeLine(): Int = layout?.getLineForOffset(selectionStart.coerceAtLeast(0)) ?: 0

    private fun drawBand(canvas: Canvas, line: Int, color: Int) {
        val lines = layout?.takeIf { line < it.lineCount } ?: return
        band.color = color
        canvas.drawRect(
            0f, (lines.getLineTop(line) + totalPaddingTop).toFloat(), width.toFloat(),
            (lines.getLineBottom(line) + totalPaddingTop).toFloat(), band
        )
    }

    private fun drawNumbers(canvas: Canvas, palette: ModCodeColors) {
        val lines = layout ?: return
        val x = sidewaysOffset() + gutter - 4 * density
        val active = activeLine()
        for (line in lines.getLineForVertical(windowTop - totalPaddingTop)..lines.getLineForVertical(windowBottom - totalPaddingTop)) {
            numbers.color = if (line == active) palette.text else palette.gutter
            canvas.drawText((line + 1).toString(), x, (lines.getLineBaseline(line) + totalPaddingTop).toFloat(), numbers)
        }
    }

    companion object {
        const val NO_LINE = -1
        private const val TEXT_SP = 13f
        private const val LINE_SPACING = 1.25f
        private const val SPARE_COLUMNS = 8
    }
}

/** 换行后沿用这一行的缩进，括号没有闭合就多缩进一级 */
internal fun indentAfter(text: CharSequence, at: Int): String {
    val line = text.subSequence(text.lastIndexOf('\n', at - 1) + 1, at)
    val indent = line.takeWhile { it == ' ' || it == '\t' }.toString()
    return if (line.trimEnd().lastOrNull() in OPENING) "$indent  " else indent
}

private val OPENING = setOf('{', '(', '[')
