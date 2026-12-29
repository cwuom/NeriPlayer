package moe.ouom.neriplayer.ui

import moe.ouom.neriplayer.ui.banner.shouldExpandManagedProcessingBannerFromDrag
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeriAppProcessingBannerLayoutPolicyTest {
    @Test
    fun collapsedBannerExpandsOnlyForTopDownVerticalDrag() {
        assertTrue(
            shouldExpandManagedProcessingBannerFromDrag(
                startY = 40f,
                totalX = 3f,
                totalY = 24f,
                edgePx = 96f,
                thresholdPx = 24f
            )
        )
        assertFalse(
            shouldExpandManagedProcessingBannerFromDrag(
                startY = 97f,
                totalX = 0f,
                totalY = 40f,
                edgePx = 96f,
                thresholdPx = 24f
            )
        )
        assertFalse(
            shouldExpandManagedProcessingBannerFromDrag(
                startY = 40f,
                totalX = 32f,
                totalY = 24f,
                edgePx = 96f,
                thresholdPx = 24f
            )
        )
        assertFalse(
            shouldExpandManagedProcessingBannerFromDrag(
                startY = 40f,
                totalX = 0f,
                totalY = 23.9f,
                edgePx = 96f,
                thresholdPx = 24f
            )
        )
    }

    @Test
    fun contentCaptureIncludesDragOverlayAndKeepsMiniPlayerOutside() {
        val contentLayer = scaffoldSource()
            .substringAfter("private fun AppManagedProcessingLayer(")
            .substringBefore("private fun managedProcessingBannerEnterTransition()")
        val app = appRootSource()
        val overlay = source("app/src/main/java/moe/ouom/neriplayer/ui/navigation/AppDragOverlay.kt")
            .substringAfter("internal fun AppDragOverlayHost(")

        assertTrue(contentLayer.contains("val backdrops = LocalAdvancedGlassBackdrops.current"))
        assertEquals(1, Regex("captureAdvancedGlassBackdrop\\(").findAll(contentLayer).count())
        assertTrue(
            Regex(
                "AppDragOverlayHost\\(modifier = barFocus\\.page\\.fillMaxSize\\(\\)" +
                    "\\.then\\(contentCaptureModifier\\)\\) \\{\\s*" +
                    "content\\(layoutInsets\\)\\s*\\}\\s*AppMiniPlayerOverlay\\("
            ).containsMatchIn(contentLayer)
        )
        assertFalse(app.contains(".captureAdvancedGlassBackdrop(contentGlassBackdrop)"))
        assertTrue(app.contains(".captureAdvancedGlassBackdrop(backgroundGlassBackdrop)"))
        assertTrue(overlay.contains("modifier = modifier"))
        assertTrue(
            Regex("\\.drawWithContent \\{\\s*drawContent\\(\\)\\s*overlay.draw\\(this\\)\\s*\\}")
                .containsMatchIn(overlay)
        )
    }

    // 根布局拆在多个 NeriApp*.kt 中，背景采样和内容采样的约束要覆盖整个根场景
    private fun appRootSource(): String {
        val app = sourceFile("app/src/main/java/moe/ouom/neriplayer/ui/NeriApp.kt")
        return app.parentFile?.listFiles { file -> file.isFile && file.name.startsWith("NeriApp") }
            .orEmpty()
            .sortedBy { it.name }
            .joinToString("\n") { it.readText() }
    }

    private fun scaffoldSource(): String =
        source("app/src/main/java/moe/ouom/neriplayer/ui/navigation/AppNavigationScaffold.kt")

    private fun source(path: String): String = sourceFile(path).readText()

    private fun sourceFile(path: String): File {
        var directory = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(directory, path)
            if (candidate.isFile) return candidate
            directory = directory.parentFile ?: return@repeat
        }
        error("project source file not found: $path")
    }
}
