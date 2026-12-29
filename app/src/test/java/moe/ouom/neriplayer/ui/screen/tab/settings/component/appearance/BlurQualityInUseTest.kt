package moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.ui.effect.glass.ADVANCED_GLASS_MIN_SDK
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassController
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class BlurQualityInUseTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val title = context.getString(CoreCommonR.string.settings_advanced_blur_quality)
    private val low = context.getString(CoreCommonR.string.settings_advanced_blur_quality_low)
    private val default = context.getString(CoreCommonR.string.settings_advanced_blur_quality_default)
    private val picked = mutableListOf<AdvancedBlurQuality>()

    @Test
    fun `the row shows the quality on screen and picking the default is still possible`() {
        showRow(blurEnabled = true)

        composeRule.onNodeWithText(low).assertExists()
        composeRule.onNodeWithText(default).assertDoesNotExist()

        composeRule.onNodeWithText(title).performClick()
        composeRule.onNodeWithText(default).performClick()

        composeRule.runOnIdle { assertEquals(listOf(AdvancedBlurQuality.Default), picked) }
    }

    @Test
    fun `the row shows the saved quality where nothing is blurred`() {
        showRow(blurEnabled = false)

        composeRule.onNodeWithText(default).assertExists()
        composeRule.onNodeWithText(low).assertDoesNotExist()
    }

    /** 存着默认，实际用的是更省的一档 */
    private fun showRow(blurEnabled: Boolean) {
        val controller = AdvancedGlassController(
            sdkInt = ADVANCED_GLASS_MIN_SDK,
            advancedBlurEnabled = blurEnabled,
            enhancedAdvancedBlurEnabled = false,
            backendReady = true,
            advancedBlurQuality = AdvancedBlurQuality.Low
        )
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAdvancedGlassController provides controller) {
                    AdvancedBlurQualitySettingItem(
                        quality = AdvancedBlurQuality.Default,
                        enhancedAdvancedBlurEnabled = false,
                        onQualityChange = { picked += it }
                    )
                }
            }
        }
    }
}
