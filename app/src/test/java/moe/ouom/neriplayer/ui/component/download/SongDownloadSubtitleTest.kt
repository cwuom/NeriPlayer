package moe.ouom.neriplayer.ui.component.download

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w800dp-h400dp-mdpi")
class SongDownloadSubtitleTest {
    @get:Rule
    val rule = createComposeRule()

    private fun widthOf(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot().width

    @Test
    fun aSecondaryPartIsShownWholeOrNotAtAll() {
        val room = mutableStateOf(700.dp)
        rule.setContent {
            MaterialTheme {
                Box(Modifier.width(room.value)) {
                    SongDownloadSubtitle("Apr 21, 2020", downloaded = true, contentDescription = "Downloaded", extra = " · 2.8M plays")
                }
            }
        }
        val date = widthOf("Apr 21, 2020")
        val plays = widthOf(" · 2.8M plays")
        assertTrue("both fit", plays > 0.dp)

        // 加上右边的“已下载”图标，差一点就放不下
        room.value = date + plays + 21.dp
        rule.waitForIdle()
        assertEquals("a cut number would be wrong", 0.dp, widthOf(" · 2.8M plays"))
        assertEquals(date, widthOf("Apr 21, 2020"))
        rule.onNodeWithContentDescription("Downloaded").assertIsDisplayed()

        room.value = date + plays + 23.dp
        rule.waitForIdle()
        assertEquals("it comes back when there is room", plays, widthOf(" · 2.8M plays"))
    }
}
