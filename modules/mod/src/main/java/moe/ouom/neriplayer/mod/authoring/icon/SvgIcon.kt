package moe.ouom.neriplayer.mod.authoring.icon

import moe.ouom.neriplayer.mod.manifest.ModIcon

/** 图标的一层。[stroke] 不为空时只描边，[evenOdd] 表示重叠的部分镂空 */
data class IconShape(val path: String, val stroke: Double? = null, val evenOdd: Boolean = false)

/** 读不进来的原因，界面上要说清楚怎么办 */
enum class SvgProblem { NotAnIcon, Unsupported, TooDetailed }

class SvgException(val problem: SvgProblem) : IllegalArgumentException(problem.name)

/**
 * 从别处复制来的图标，换算到 24×24 的画布上
 *
 * 认得整段 SVG 代码，也认得单独一段路径。填充、描边和常见的几何形状都可以；
 * 带渐变、图片、文字或变换的画法没法用一段路径表示，直接说明不支持
 */
class SvgIcon private constructor(val shapes: List<IconShape>) {
    /** 写进清单 `@icon` 的样子。清单里只有一条路径，线条和填充混在一起时全部按线条画 */
    val manifestText: String
        get() {
            val stroke = shapes.mapNotNull { it.stroke }.maxOrNull()
            return (if (stroke == null) "" else "${ModIcon.STROKE}${SvgPath.format(stroke)} ") + shapes.joinToString("") { it.path }
        }

    companion object {
        const val SIZE = 24.0
        private const val MAX_SOURCE_CHARS = 64 * 1024
        private const val MAX_PATH_CHARS = 4000 // 清单里的图标最多 4096 个字符
        private val TAG = Regex("""<(/?[a-zA-Z][\w:.-]*)((?:[^<>"']|"[^"]*"|'[^']*')*)>""")
        private val ATTRIBUTE = Regex("""([a-zA-Z][\w:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
        private val STYLE = Regex("""([\w-]+)\s*:\s*([^;]+)""")
        private val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
        private val SPACES = Regex("""[\s,]+""")

        /** 放在这里的形状只是定义，本身不会画出来 */
        private val DEFINITIONS = Regex("""<defs\b(?:[^>]*/>|.*?</defs\s*>)""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        /** 画布以外、不影响形状的标签 */
        private val HARMLESS = setOf("svg", "g", "title", "desc", "defs", "metadata", "style")

        fun read(source: String): SvgIcon {
            val text = source.trim()
            if (text.length > MAX_SOURCE_CHARS) throw SvgException(SvgProblem.TooDetailed)
            val shapes = if ('<' in text) markup(text) else listOf(IconShape(moved(text, View.Default)))
            if (shapes.isEmpty()) throw SvgException(SvgProblem.NotAnIcon)
            if (shapes.size > ModIcon.MAX_LAYERS || shapes.sumOf { it.path.length } > MAX_PATH_CHARS) throw SvgException(SvgProblem.TooDetailed)
            return SvgIcon(shapes)
        }

        private fun markup(text: String): List<IconShape> {
            val tags = TAG.findAll(text.replace(COMMENT, "").replace(DEFINITIONS, "")).map { it.groupValues[1].lowercase() to attributes(it.groupValues[2]) }.toList()
            val canvas = tags.firstOrNull { it.first == "svg" }?.second ?: throw SvgException(SvgProblem.NotAnIcon)
            val view = View.of(canvas)
            // 组上写的填充和描边对里面的形状都有效
            val groups = ArrayDeque(listOf(canvas))
            return tags.mapNotNull { (name, attributes) ->
                if ("transform" in attributes) throw SvgException(SvgProblem.Unsupported)
                if (name == "g") groups += groups.last() + attributes
                if (name == "/g" && groups.size > 1) groups.removeLast()
                if (name in HARMLESS || name.startsWith('/')) null else shape(name, groups.last() + attributes, view)
            }
        }

        private fun attributes(text: String): Map<String, String> = buildMap {
            ATTRIBUTE.findAll(text).forEach { put(it.groupValues[1], it.groupValues[2] + it.groupValues[3]) }
            get("style")?.let { style -> STYLE.findAll(style).forEach { put(it.groupValues[1], it.groupValues[2].trim()) } }
        }

        /** 什么都不画的形状是图标网站用来占满画布的透明方块，跳过 */
        private fun shape(name: String, attributes: Map<String, String>, view: View): IconShape? {
            val outline = SvgShapes.path(name, attributes) ?: throw SvgException(SvgProblem.Unsupported)
            val filled = attributes["fill"] != "none" && name != "line"
            val stroked = attributes["stroke"].let { it != null && it != "none" }
            if (attributes.values.any { it.startsWith("url(") }) throw SvgException(SvgProblem.Unsupported)
            if (!filled && !stroked) return null
            val width = if (filled) null else (attributes["stroke-width"]?.removeSuffix("px")?.toDoubleOrNull() ?: 1.0) * view.scale
            return IconShape(moved(outline, view), width?.let { SvgPath.format(it).toDouble() }, filled && attributes["fill-rule"] == "evenodd")
        }

        private fun moved(path: String, view: View): String =
            (SvgPath.parse(path) ?: throw SvgException(SvgProblem.NotAnIcon)).moved(view.scale, view.dx, view.dy)
    }

    /** 不是正方形的画布按长边缩放，居中放 */
    private class View(val scale: Double, val dx: Double, val dy: Double) {
        companion object {
            val Default = View(1.0, 0.0, 0.0)

            fun of(canvas: Map<String, String>): View {
                val box = canvas["viewBox"]?.trim()?.split(SPACES)?.mapNotNull(String::toDoubleOrNull)
                    ?: listOf(0.0, 0.0, size(canvas["width"]), size(canvas["height"]))
                if (box.size != 4 || box[2] <= 0.0 || box[3] <= 0.0) throw SvgException(SvgProblem.NotAnIcon)
                val scale = SIZE / maxOf(box[2], box[3])
                return View(scale, (SIZE - box[2] * scale) / 2 - box[0] * scale, (SIZE - box[3] * scale) / 2 - box[1] * scale)
            }

            private fun size(text: String?): Double = text?.removeSuffix("px")?.toDoubleOrNull() ?: SIZE
        }
    }
}

/** 把基本形状写成路径 */
private object SvgShapes {
    fun path(name: String, attributes: Map<String, String>): String? {
        val number = { key: String -> attributes[key]?.removeSuffix("px")?.toDoubleOrNull() ?: 0.0 }
        return when (name) {
            "path" -> attributes["d"]
            "circle" -> ellipse(number("cx"), number("cy"), number("r"), number("r"))
            "ellipse" -> ellipse(number("cx"), number("cy"), number("rx"), number("ry"))
            "rect" -> {
                // 只写了一个半径时另一个跟它一样
                val radius = listOf("rx" to "ry", "ry" to "rx").map { (own, other) -> number(if (own in attributes) own else other) }
                rect(number("x"), number("y"), number("width"), number("height"), radius[0], radius[1])
            }
            "line" -> "M${number("x1")} ${number("y1")}L${number("x2")} ${number("y2")}"
            "polyline" -> attributes["points"]?.let { "M$it" }
            "polygon" -> attributes["points"]?.let { "M${it}Z" }
            else -> null
        }
    }

    private fun ellipse(x: Double, y: Double, rx: Double, ry: Double) =
        "M${x - rx} ${y}a$rx $ry 0 1 0 ${2 * rx} 0a$rx $ry 0 1 0 ${-2 * rx} 0Z"

    private fun rect(x: Double, y: Double, width: Double, height: Double, roundX: Double, roundY: Double): String {
        val rx = minOf(roundX, width / 2)
        val ry = minOf(roundY, height / 2)
        if (rx <= 0.0 || ry <= 0.0) return "M$x ${y}h${width}v${height}h${-width}Z"
        fun corner(dx: Double, dy: Double) = "a$rx $ry 0 0 1 $dx $dy"
        return "M${x + rx} ${y}h${width - 2 * rx}" + corner(rx, ry) + "v${height - 2 * ry}" + corner(-rx, ry) +
            "h${2 * rx - width}" + corner(-rx, -ry) + "v${2 * ry - height}" + corner(rx, -ry) + "Z"
    }
}
