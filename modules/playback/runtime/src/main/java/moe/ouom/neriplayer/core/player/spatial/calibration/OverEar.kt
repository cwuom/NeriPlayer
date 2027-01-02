package moe.ouom.neriplayer.core.player.spatial.calibration

/** 名字里有这些的都是塞进耳朵的，哪怕同一个系列里也有头戴的 */
private val InEar = Regex("buds(?! studio)|earphone|tws|true wireless|in-ear|入耳|耳塞", RegexOption.IGNORE_CASE)

/** 常见的头戴式，按品牌排 */
private val OverEar = listOf(
    "airpods max", "beats (studio|solo)", "(?<![a-z])WH-", "\\bULT WEAR", "\\bMDR-(1|XB[5-9]50|ZX|HW)", "\\bINZONE H",
    "bose (QC ?[2-4]5|quietcomfort ?[2-4]5|NC ?700|noise cancelling)", "(bose|nothing|cmf|surface|sonos|soundcore).*(headphone|\\bace\\b)",
    "\\bmomentum ?[2-9]\\b", "\\baccentum(?! true)", "\\bHD ?[1-9]\\d\\d", "\\bHDB ?\\d", "\\bPXC ?\\d",
    "jbl.*(tune ?[5-7]\\d\\d ?(bt|nc)|live ?[4-7]\\d\\d ?(bt|nc)|tour one)", "soundcore.*(life (q|tune)|space (q|one))", "freebuds studio", "edifier.*\\bW(H?[89]\\d\\d|80)",
    "marshall.*(major|monitor|mid)\\b", "^(major|monitor) (i|v)", "\\bATH-(M|S\\d|SR|WS|ANC[579]|DSR|WB)", "\\bTAH\\d", "crusher|\\bhesh\\b",
    "\\bPx[578]\\b", "beoplay h", "\\bQCY H\\d", "sonoflow", "bathys", "aventho|amiron", "aonic ?[45]0\\b", "elite ?[48]5h", "evolve", "arctis|hyperx cloud|barracuda",
    "over-ear|on-ear|头戴|頭戴"
).joinToString("|").toRegex(RegexOption.IGNORE_CASE)

/**
 * 看名字是不是头戴式。头戴的没有出声口可以贴住麦克风，不主动请用户校准
 *
 * 系统只说“是耳机”，不说戴在头上还是塞进耳朵，只能认常见的型号；改过名字的、不认识的都当作不是，照常提示
 */
internal fun isOverEar(name: String): Boolean = OverEar.containsMatchIn(name) && !InEar.containsMatchIn(name)
