package moe.ouom.neriplayer.core.player.spatial.calibration

import org.junit.Assert.assertEquals
import org.junit.Test

/** 头戴的不主动请用户校准；认不准的照常提示，不能把塞进耳朵的当成头戴 */
class OverEarTest {
    @Test
    fun `well known headphones are told from earbuds by name`() {
        val overEar = listOf(
            "AirPods Max", "小明的 AirPods Max", "Beats Studio3", "Beats Studio Pro", "Beats Solo 4", "WH-1000XM5", "LE_WH-1000XM6", "WH-CH720N", "ULT WEAR", "MDR-1000X",
            "Bose QC35 II", "Bose QuietComfort 45", "Bose NC 700 HP", "Bose QC Ultra Headphones", "Nothing Headphone (1)", "Sonos Ace", "MOMENTUM 4", "HD 450BT", "ACCENTUM Plus",
            "JBL TUNE770NC", "JBL Live 670NC", "JBL Tour One M2", "soundcore Life Q30", "soundcore Space One", "EDIFIER W820NB", "EDIFIER WH950NB", "HUAWEI FreeBuds Studio",
            "MAJOR IV", "Marshall Monitor II", "ATH-M50xBT2", "ATH-S220BT", "QCY H3", "1MORE SonoFlow", "某某头戴式耳机"
        )
        val others = listOf(
            "AirPods Pro", "AirPods", "OPPO Enco X3", "OnePlus Buds Pro 3", "WF-1000XM5", "Galaxy Buds3 Pro", "Beats Studio Buds +", "Beats Fit Pro", "Bose QC Ultra Earbuds", "Bose QC Earbuds II",
            "MOMENTUM TW3", "MOMENTUM True Wireless 4", "ACCENTUM True Wireless", "JBL TUNE BUDS", "JBL TUNE230NC TWS", "JBL Tour Pro 3", "soundcore Liberty 4", "EDIFIER NeoBuds Pro", "EDIFIER W200T",
            "HUAWEI FreeBuds Pro 4", "Ear (a)", "ATH-CKS50TW", "QCY T13", "Redmi Buds 6", "MDR-EX750BT", "XM5", "wired", ""
        )
        assertEquals(emptyList<String>(), overEar.filterNot(::isOverEar))
        assertEquals(emptyList<String>(), others.filter(::isOverEar))
    }

    @Test
    fun `only earbuds without a result are asked about`() {
        fun asks(name: String, skipped: Boolean = false) = HeadphoneStatus(name, profile = null, skipped = skipped).asks

        assertEquals(listOf(true, false, false), listOf(asks("AirPods Pro"), asks("AirPods Pro", skipped = true), asks("AirPods Max")))
    }
}
