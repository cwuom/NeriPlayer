package moe.ouom.neriplayer.ui.screen.tab.settings.about.icon

import androidx.compose.ui.geometry.Offset
import java.io.File
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.core.appicon.IconCrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppIconCropStateTest {
    private val center = Offset(0.5f, 0.5f)

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `starts with the largest centered square`() {
        assertEquals(IconCrop(left = 50f, top = 0f, size = 100f), AppIconCropState(200, 100).crop)
    }

    @Test
    fun `dragging moves the picture with the finger and stops at its edge`() {
        val state = AppIconCropState(200, 100)

        state.transform(center, pan = Offset(0.2f, 0.2f), zoom = 1f)
        assertEquals(IconCrop(left = 30f, top = 0f, size = 100f), state.crop)

        state.transform(center, pan = Offset(5f, 0f), zoom = 1f)
        assertEquals(0f, state.crop.left, 0f)
    }

    @Test
    fun `zooming keeps the point under the fingers still`() {
        val state = AppIconCropState(100, 100)

        state.transform(Offset(0.25f, 0.75f), pan = Offset.Zero, zoom = 2f)

        assertEquals(IconCrop(left = 12.5f, top = 37.5f, size = 50f), state.crop)
    }

    @Test
    fun `zoom is limited in both directions`() {
        val state = AppIconCropState(120, 120)

        state.transform(center, Offset.Zero, zoom = 100f)
        assertEquals(20f, state.crop.size, 0f)
        state.transform(center, Offset.Zero, zoom = 0.001f)
        assertEquals(IconCrop(0f, 0f, 120f), state.crop)
    }

    @Test
    fun `draft follows the last tapped tile without touching the saved image`() {
        val current = AppIconSelection(AppIconPreset.INK, customImage = File("icon.jpg"), useCustomImage = true)

        assertEquals(current, appIconDraft(current, draftId = null, staged = null))
        assertEquals(
            AppIconSelection(AppIconPreset.GOLD, File("icon.jpg"), useCustomImage = false),
            appIconDraft(current, appIconDraftId(AppIconPreset.GOLD), staged = null)
        )
        assertEquals(AppIconSelection(), appIconDraft(AppIconSelection(), appIconDraftId(null), staged = null))

        val staged = File("staged.jpg")
        val stagedDraft = appIconDraft(current, appIconDraftId(null), staged)
        assertEquals(staged, stagedDraft.activeCustomImage)
        assertEquals(current.preset, stagedDraft.preset)
    }

    @Test
    fun `restored draft is ignored once it is in use or gone`() {
        val staged = folder.newFile("custom_new.jpg")
        val before = AppIconSelection(customImage = File("custom_old.jpg"), useCustomImage = true)
        assertEquals(staged, usableStagedIcon(before, staged.path))

        // 启用后文件换了目录，名字不变
        val applied = before.copy(customImage = File("files/custom_new.jpg"))
        assertNull(usableStagedIcon(applied, staged.path))

        staged.delete()
        assertNull(usableStagedIcon(before, staged.path))
        assertNull(usableStagedIcon(before, path = null))
    }
}
