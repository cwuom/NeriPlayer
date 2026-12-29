package moe.ouom.neriplayer.ui.component.download

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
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
                    SongDownloadSubtitle("Apr 21, 2020", downloaded = true, contentDescription = "Downloaded", extra = listOf(" · 2.8M plays"))
                }
            }
        }
        val date = widthOf("Apr 21, 2020")
        val plays = widthOf(" · 2.8M plays")
        assertTrue("both fit", plays > 0.dp)

        // 加上右边的“已下载”图标，差一点就放不下
        room.value = date + plays + 21.dp
        rule.waitForIdle()
        rule.onNodeWithText(" · 2.8M plays").assertIsNotDisplayed()
        assertEquals(date, widthOf("Apr 21, 2020"))
        rule.onNodeWithContentDescription("Downloaded").assertIsDisplayed()

        room.value = date + plays + 23.dp
        rule.waitForIdle()
        assertEquals("it comes back when there is room", plays, widthOf(" · 2.8M plays"))
    }

    @Test
    fun aNameIsLeftOutWhereOnlyAnEllipsisWouldFitButAShortOneStays() {
        // 测试环境里一个字只有 1 像素宽，名字得够长才写不下
        val name = "A band with a name that goes on and on and on"
        val room = mutableStateOf(100.dp)
        rule.setContent {
            MaterialTheme {
                Box(Modifier.width(room.value).testTag("line")) { SongDownloadSubtitle(name, downloaded = false) }
                Box(Modifier.width(28.dp)) { SongDownloadSubtitle("U2", downloaded = false) }
            }
        }
        rule.onNodeWithText(name).assertIsDisplayed()
        rule.onNodeWithText("U2").assertIsDisplayed()

        room.value = 28.dp
        rule.waitForIdle()
        rule.onNodeWithTag("line").assertHeightIsEqualTo(0.dp)
    }

    @Test
    fun aShortPartIsNotShownInPlaceOfALongerOneBeforeIt() {
        val room = mutableStateOf(700.dp)
        rule.setContent {
            MaterialTheme {
                Box(Modifier.width(room.value)) {
                    SongDownloadSubtitle("", downloaded = false, extra = listOf("April 21, 2020", " · 28"))
                }
            }
        }
        val date = widthOf("April 21, 2020")
        rule.onNodeWithText(" · 28").assertIsDisplayed()

        room.value = date + 1.dp
        rule.waitForIdle()
        rule.onNodeWithText("April 21, 2020").assertIsDisplayed()
        rule.onNodeWithText(" · 28").assertIsNotDisplayed()

        room.value = date - 1.dp
        rule.waitForIdle()
        rule.onNodeWithText("April 21, 2020").assertIsNotDisplayed()
        rule.onNodeWithText(" · 28").assertIsNotDisplayed()
    }
}
