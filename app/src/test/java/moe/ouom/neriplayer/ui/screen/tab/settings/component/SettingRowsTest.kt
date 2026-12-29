package moe.ouom.neriplayer.ui.screen.tab.settings.component

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingRowsTest {
    @Test
    fun theReasonFollowsTheDescriptionWithoutASecondStop() {
        assertEquals("Hold to switch · Not used here", withBlockedReason("Hold to switch.", "Not used here"))
        assertEquals("長押しで切替 · 使えません", withBlockedReason("長押しで切替。", "使えません"))
        assertEquals("Hold to switch · Not used here", withBlockedReason("Hold to switch", "Not used here"))
    }

    @Test
    fun aRowThatWorksKeepsItsDescription() = assertEquals("Hold to switch.", withBlockedReason("Hold to switch.", null))
}
