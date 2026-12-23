package moe.ouom.neriplayer.ui.screen.tab.settings.about.icon

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class AppIconQuickPickerTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    @After
    fun clear() {
        context.getSharedPreferences("app_icon", Context.MODE_PRIVATE).edit().clear().commit()
        context.filesDir.resolve("app_icon").deleteRecursively()
        AppIconStore.resetForTesting()
    }

    @Test
    fun `tapping an icon uses it at once`() {
        show()
        node(R.string.app_icon_classic).assertIsSelected()

        node(R.string.app_icon_vinyl).performClick()

        assertEquals(AppIconPreset.VINYL, AppIconStore.current(context).preset)
        node(R.string.app_icon_vinyl).assertIsSelected()
        node(R.string.app_icon_classic).assertIsNotSelected()
    }

    @Test
    fun `an icon chosen after a picture keeps the picture for later`() {
        val staged = AppIconStore.stageCustomImage(context) { it.writeText("picture") }
        AppIconStore.useStagedImage(context, staged)
        show()
        node(R.string.app_icon_custom).assertIsSelected()
        node(R.string.app_icon_note_custom).assertExists()

        node(R.string.app_icon_ink).performClick()
        node(R.string.app_icon_note_custom).assertDoesNotExist()

        val picked = AppIconStore.current(context)
        assertNull(picked.activeCustomImage)
        assertSame(AppIconPreset.INK, picked.preset)
        assertEquals("picture", picked.customImage?.readText())
    }

    private fun show() = composeRule.setContent { Column { AppIconQuickPicker() } }

    private fun node(title: Int) = composeRule.onNodeWithText(context.getString(title))
}
