package moe.ouom.neriplayer.ui.component.common

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentedLabelScaleTest {
    @Test
    fun `labels that fit keep their size`() {
        assertEquals(1f, segmentedLabelScale(widest = 40.dp, available = 40.dp), 0f)
        assertEquals(1f, segmentedLabelScale(widest = 0.dp, available = 40.dp), 0f)
    }

    @Test
    fun `a label that is slightly too wide shrinks to just below the available width`() {
        assertEquals(0.776f, segmentedLabelScale(widest = 50.dp, available = 40.dp), 0.001f)
    }

    @Test
    fun `text never shrinks below a readable size`() {
        assertEquals(0.7f, segmentedLabelScale(widest = 200.dp, available = 40.dp), 0f)
        assertEquals(0.7f, segmentedLabelScale(widest = 200.dp, available = (-4).dp), 0f)
    }
}
