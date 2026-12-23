package moe.ouom.neriplayer.ui.screen.mod

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ModSoundRowTest {
    @Test
    fun everyReasonIsExplained() {
        assertEquals(CoreCommonR.string.mod_sound_active, modSoundText(null))
        val reasons = AudioChainReason.entries.map { it.id } - AudioChainReason.UNAVAILABLE.id + listOf("permission", "full")
        for (reason in reasons) assertNotEquals(reason, CoreCommonR.string.mod_sound_unavailable, modSoundText(reason))
        assertEquals("a reason of a later version", CoreCommonR.string.mod_sound_unavailable, modSoundText("later"))
    }

    @Test
    fun theLoadIsShortInEveryLanguage() {
        assertEquals("0.3", modSoundLoad(0.31f))
        assertEquals("12.0", modSoundLoad(12f))
    }
}
