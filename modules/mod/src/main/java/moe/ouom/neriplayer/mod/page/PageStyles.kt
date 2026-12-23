package moe.ouom.neriplayer.mod.page

import moe.ouom.neriplayer.mod.ui.ModColors

/** 一种颜色。[role] 是主题色的名字，跟着深浅色和主题变；写死的颜色是 [argb]。[alpha] 再乘上一层透明度 */
data class PageColor(val role: String? = null, val argb: Int? = null, val alpha: Float = 1f) {
    companion object {
        /** 能用名字写的主题色，和应用自己用的是同一套 */
        val ROLES: Set<String> = setOf(
            "primary", "onPrimary", "primaryContainer", "onPrimaryContainer",
            "secondary", "onSecondary", "secondaryContainer", "onSecondaryContainer",
            "tertiary", "onTertiary", "tertiaryContainer", "onTertiaryContainer",
            "error", "onError", "errorContainer", "onErrorContainer",
            "background", "onBackground", "surface", "onSurface", "surfaceVariant", "onSurfaceVariant",
            "surfaceContainerLowest", "surfaceContainerLow", "surfaceContainer", "surfaceContainerHigh", "surfaceContainerHighest",
            "inverseSurface", "inverseOnSurface", "inversePrimary", "outline", "outlineVariant", "transparent", "black", "white"
        )

        /** `primary`、`primary/0.4`、`#4F6BED` 或者 `#804F6BED`，八位的前两位是透明度，和别处的颜色写法一样 */
        fun parse(text: String): PageColor? {
            val name = text.substringBefore('/')
            val alpha = if (name == text) 1f else text.substringAfter('/').toFloatOrNull()?.takeIf { it in 0f..1f } ?: return null
            return if (name in ROLES) PageColor(role = name, alpha = alpha) else ModColors.parse(name)?.let { PageColor(argb = it, alpha = alpha) }
        }
    }
}

/** 按 [angle] 度方向渐变，0 是从左到右，90 是从上到下 */
data class PageGradient(val colors: List<PageColor>, val angle: Float = 90f)

data class PageBorder(val width: Float, val color: PageColor)

/** 四条边各留多少 */
data class PageEdges(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f) {
    val isZero: Boolean get() = this == Zero

    companion object {
        val Zero = PageEdges()
    }
}

/** [dp] 是写死的大小，[part] 是占上一层的多少，1 就是占满。都为空时由内容决定 */
data class ViewSize(val dp: Float? = null, val part: Float? = null)

enum class ViewAlign { Start, Center, End, Stretch }

enum class ViewJustify { Start, Center, End, Between, Around, Evenly }

/**
 * 一块内容的大小、底色和位置
 *
 * [corners] 是左上、右上、右下、左下的圆角，[FULL_CORNER] 表示圆到底。
 * 旋转、缩放、透明、虚化和 [offsetX]、[offsetY] 只改怎么画，不挤开旁边的内容
 */
data class ViewStyle(
    val padding: PageEdges = PageEdges.Zero,
    val gap: Float = 0f,
    val align: ViewAlign = ViewAlign.Start,
    val justify: ViewJustify = ViewJustify.Start,
    val width: ViewSize? = null,
    val height: ViewSize? = null,
    val weight: Float? = null,
    val ratio: Float? = null,
    val color: PageColor? = null,
    val gradient: PageGradient? = null,
    val border: PageBorder? = null,
    val corners: List<Float> = emptyList(),
    val shadow: Float = 0f,
    val alpha: Float = 1f,
    val rotate: Float = 0f,
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val blur: Float = 0f
) {
    companion object {
        val Plain = ViewStyle()
        const val FULL_CORNER = 1_000f
    }
}

enum class PageTextAlign { Start, Center, End }

/** 文字的大小、粗细和颜色，没写的跟着 `style` 走。[lines] 是最多几行，0 是不限 */
data class PageTextLook(
    val size: Float? = null, val weight: Int? = null, val color: PageColor? = null, val align: PageTextAlign? = null, val lines: Int = 0
) {
    companion object {
        val Plain = PageTextLook()
    }
}

/** 一段样子相同的文字。[url] 是网页，打开以前应用会把完整地址给用户看 */
data class PageSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val color: PageColor? = null,
    val size: Float? = null,
    val url: String? = null,
    val action: ModPageAction? = null
)

enum class ParagraphKind { Body, Heading, Item, Quote, Code }

/** 一段文字。[level] 是标题的级别或者列表缩进了几层，[marker] 是列表前面的圆点或者序号 */
data class PageParagraph(val spans: List<PageSpan>, val kind: ParagraphKind = ParagraphKind.Body, val level: Int = 0, val marker: String = "") {
    val text: String get() = spans.joinToString("", transform = PageSpan::text)
}
