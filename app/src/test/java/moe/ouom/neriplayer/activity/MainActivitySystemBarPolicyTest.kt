package moe.ouom.neriplayer.activity

import android.content.res.Configuration
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivitySystemBarPolicyTest {

    @Test
    fun `large landscape displays without car flags keep navigation by default`() {
        val default = AutoSettingsSchema.general.hideTabletNavigationBar.defaultValue
        assertFalse(shouldHideTabletNavigationBar(720, isLandscape = true, safeModeActive = false,
            hideRequested = default, uiMode = Configuration.UI_MODE_TYPE_NORMAL, isAutomotive = false))
    }

    @Test
    fun `only landscape tablets can opt into hiding the navigation bar`() {
        assertTrue(hidesAfterOptIn(600))
        assertTrue(hidesAfterOptIn(800))
        assertFalse(hidesAfterOptIn(599))
        assertFalse(hidesAfterOptIn(360))
    }

    @Test
    fun `car mode and automotive hardware each override a saved opt in`() {
        val carMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES
        assertFalse(hidesAfterOptIn(720, uiMode = carMode))
        assertFalse(hidesAfterOptIn(800, isAutomotive = true))
    }

    @Test
    fun `portrait and safe mode always retain navigation`() {
        for (width in listOf(360, 599, 600, 800)) {
            assertFalse(hidesAfterOptIn(width, isLandscape = false))
            assertFalse(hidesAfterOptIn(width, isLandscape = false, safeModeActive = true))
            assertFalse(hidesAfterOptIn(width, safeModeActive = true))
        }
    }

    private fun hidesAfterOptIn(
        width: Int,
        isLandscape: Boolean = true,
        safeModeActive: Boolean = false,
        uiMode: Int = Configuration.UI_MODE_TYPE_NORMAL,
        isAutomotive: Boolean = false
    ) = shouldHideTabletNavigationBar(width, isLandscape, safeModeActive, hideRequested = true,
        uiMode = uiMode, isAutomotive = isAutomotive)

    @Test
    fun `now playing uses light system bar icons in a light app theme`() {
        assertTrue(
            shouldUseLightSystemBarIcons(
                isDarkTheme = false,
                isNowPlayingVisible = true
            )
        )
    }

    @Test
    fun `non player screens continue to follow the app theme`() {
        assertFalse(
            shouldUseLightSystemBarIcons(
                isDarkTheme = false,
                isNowPlayingVisible = false
            )
        )
        assertTrue(
            shouldUseLightSystemBarIcons(
                isDarkTheme = true,
                isNowPlayingVisible = false
            )
        )
    }
}
