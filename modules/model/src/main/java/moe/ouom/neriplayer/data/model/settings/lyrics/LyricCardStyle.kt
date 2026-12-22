package moe.ouom.neriplayer.data.model.settings.lyrics

/** 歌词图片的版式。[id] 会存进设置和备份，不能随显示名称变化。 */
enum class LyricCardTheme(
    val id: String,
    val defaultFont: LyricCardFont = LyricCardFont.SANS,
    val defaultAlign: LyricCardAlign = LyricCardAlign.START
) {
    COVER("cover"),
    POSTER("poster"),
    INSTANT("instant", LyricCardFont.SERIF, LyricCardAlign.CENTER),
    VINYL("vinyl", defaultAlign = LyricCardAlign.CENTER),
    LETTER("letter", LyricCardFont.SERIF, LyricCardAlign.CENTER),
    SOLID("solid"),
    TICKET("ticket")
}

/** [heightPerWidth] 为空时高度跟着歌词走，选多少行都放得下。 */
enum class LyricCardRatio(val id: String, val heightPerWidth: Float?) {
    AUTO("auto", null),
    SQUARE("1:1", 1f),
    PORTRAIT("3:4", 4f / 3f),
    STORY("9:16", 16f / 9f)
}

enum class LyricCardFont(val id: String) { SANS("sans"), SERIF("serif") }

enum class LyricCardAlign(val id: String) { START("start"), CENTER("center") }

/** 歌词图片的样式。[font] 和 [align] 为空时用版式自己的默认值，[colorHex] 为空时从图片取色。 */
data class LyricCardStyle(
    val theme: LyricCardTheme = LyricCardTheme.COVER,
    val ratio: LyricCardRatio = LyricCardRatio.AUTO,
    val colorHex: String? = null,
    val font: LyricCardFont? = null,
    val align: LyricCardAlign? = null,
    val textPercent: Int = DefaultTextPercent,
    val blurPercent: Int = DefaultBlurPercent,
    val showTranslation: Boolean = true,
    val showSongInfo: Boolean = true,
    val showBrand: Boolean = true
) {
    val effectiveFont: LyricCardFont get() = font ?: theme.defaultFont
    val effectiveAlign: LyricCardAlign get() = align ?: theme.defaultAlign

    /** 换版式时字体和对齐回到新版式的默认值，其余选择保留。 */
    fun withTheme(next: LyricCardTheme): LyricCardStyle = copy(theme = next, font = null, align = null)

    /** 只写和默认不同的项；全部默认时是空串。 */
    fun encode(): String {
        val plain = LyricCardStyle()
        return buildList {
            if (theme != plain.theme) add("theme=${theme.id}")
            if (ratio != plain.ratio) add("ratio=${ratio.id}")
            colorHex?.let { add("color=$it") }
            font?.let { add("font=${it.id}") }
            align?.let { add("align=${it.id}") }
            if (textPercent != plain.textPercent) add("text=$textPercent")
            if (blurPercent != plain.blurPercent) add("blur=$blurPercent")
            if (!showTranslation) add("translation=0")
            if (!showSongInfo) add("song=0")
            if (!showBrand) add("brand=0")
        }.joinToString(";")
    }

    companion object {
        const val DefaultTextPercent = 100
        const val DefaultBlurPercent = 60
        val TextPercentRange = 60..150
        val BlurPercentRange = 0..100
        private val HexColor = Regex("[0-9A-Fa-f]{6}")

        /** 认不出的项按默认处理，旧版本读到新版本的数据也不会出错。 */
        fun decode(raw: String): LyricCardStyle {
            val values = raw.split(';').mapNotNull { part ->
                part.split('=', limit = 2).takeIf { it.size == 2 }?.let { (key, value) -> key.trim() to value.trim() }
            }.toMap()
            val plain = LyricCardStyle()
            return LyricCardStyle(
                theme = LyricCardTheme.entries.firstOrNull { it.id == values["theme"] } ?: plain.theme,
                ratio = LyricCardRatio.entries.firstOrNull { it.id == values["ratio"] } ?: plain.ratio,
                colorHex = values["color"]?.takeIf(HexColor::matches)?.uppercase(),
                font = LyricCardFont.entries.firstOrNull { it.id == values["font"] },
                align = LyricCardAlign.entries.firstOrNull { it.id == values["align"] },
                textPercent = values["text"]?.toIntOrNull()?.coerceIn(TextPercentRange) ?: plain.textPercent,
                blurPercent = values["blur"]?.toIntOrNull()?.coerceIn(BlurPercentRange) ?: plain.blurPercent,
                showTranslation = values["translation"] != "0",
                showSongInfo = values["song"] != "0",
                showBrand = values["brand"] != "0"
            )
        }
    }
}
