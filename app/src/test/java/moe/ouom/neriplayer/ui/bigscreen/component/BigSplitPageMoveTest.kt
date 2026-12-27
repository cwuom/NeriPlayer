package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class BigSplitPageMoveTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    /** 车机转屏时分类从左边挪到上面，右边的列表还停在刚才看的地方 */
    @Test
    fun theListStaysWhereItWasWhenTheCategoriesMoveToTheTop() {
        var width by mutableStateOf(BigSplitMinWidth + 100.dp)
        lateinit var list: LazyListState
        rule.setContent {
            Box(Modifier.width(width)) {
                BigSplitPage(listOf(BigPane("a", "A", Icons.Rounded.Dns), BigPane("b", "B", Icons.Rounded.Dns)), "a", {}) {
                    list = rememberLazyListState()
                    LazyColumn(state = list) { items(80) { Box(Modifier.fillMaxWidth().height(60.dp)) } }
                }
            }
        }
        rule.runOnIdle { list.requestScrollToItem(30) }
        rule.waitForIdle()
        listOf(BigSplitMinWidth - 100.dp, BigSplitMinWidth + 100.dp).forEach { next ->
            rule.runOnIdle { width = next }
            rule.waitForIdle()
            assertEquals("$next", 30, list.firstVisibleItemIndex)
        }
    }
}
