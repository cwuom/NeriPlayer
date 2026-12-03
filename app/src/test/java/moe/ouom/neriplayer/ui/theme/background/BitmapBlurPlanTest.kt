package moe.ouom.neriplayer.ui.theme.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BitmapBlurPlanTest {

    @Test
    fun `no blur is planned without a positive finite strength`() {
        listOf(0f, -0f, -3f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { strength ->
            assertNull("strength=$strength", planBitmapBlur(strength, 1000, 500))
        }
    }

    @Test
    fun `strengths within the render script radius blur at full size`() {
        val plan = requireNotNull(planBitmapBlur(18f, 1000, 500))

        assertFalse(plan.downscaled)
        assertEquals(1000, plan.width)
        assertEquals(500, plan.height)
        assertEquals(18f, plan.radius)
    }

    @Test
    fun `tiny strengths are clamped to the smallest render script radius`() {
        assertEquals(0.1f, requireNotNull(planBitmapBlur(0.01f, 10, 10)).radius)
    }

    @Test
    fun `strong blur runs on a proportionally smaller bitmap with the maximum radius`() {
        val plan = requireNotNull(planBitmapBlur(100f, 1000, 500))

        assertTrue(plan.downscaled)
        assertEquals(250, plan.width)
        assertEquals(125, plan.height)
        assertEquals(25f, plan.radius)
    }

    @Test
    fun `downscaling is capped and never collapses to an empty bitmap`() {
        val capped = requireNotNull(planBitmapBlur(1_000f, 1000, 500))
        assertEquals(50, capped.width)
        assertEquals(25, capped.height)

        val tiny = requireNotNull(planBitmapBlur(500f, 10, 3))
        assertEquals(1, tiny.width)
        assertEquals(1, tiny.height)
    }
}
