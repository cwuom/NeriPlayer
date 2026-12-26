package moe.ouom.neriplayer.ui.bigscreen.component

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w960dp-h540dp-land")
class BigFormDraftTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var asking by mutableStateOf(false)
    private lateinit var draft: SnapshotStateMap<String, String>

    @Test
    fun whatWasTypedSurvivesAQuestionInBetween() {
        rule.setContent {
            val fields = remember { listOf(BigFormField("server", CoreCommonR.string.webdav_server_url_label, initial = "https://old.example")) }
            draft = rememberBigFormValues(fields)
            if (!asking) BigForm(fields, submitLabel = "Save", message = null, values = draft) {}
        }
        rule.runOnIdle { draft["server"] = "http://typed.example" }
        rule.onNodeWithText("http://typed.example").assertExists()
        rule.runOnIdle { asking = true }
        rule.onNodeWithText("http://typed.example").assertDoesNotExist()
        rule.runOnIdle { asking = false }
        rule.onNodeWithText("http://typed.example").assertExists()
    }

    @Test
    fun whatThePhoneLeftEmptyStaysAndIsNotSentRightAway() {
        val values = mutableMapOf("server" to "https://a.example", "name" to "old")
        assertFalse(values.takeFromPhone(mapOf("server" to "https://b.example", "password" to " secret ", "name" to "")))
        assertEquals(mapOf("server" to "https://b.example", "password" to " secret ", "name" to "old"), values)
        assertTrue(values.takeFromPhone(mapOf("server" to "https://c.example", "note" to "")))
    }

    @Test
    fun whatTheTvAlreadyKnowsMayStayEmptyOnThePhone() {
        val fields = listOf(
            BigFormField("server", CoreCommonR.string.webdav_server_url_label), BigFormField("user", CoreCommonR.string.webdav_username_label),
            BigFormField("folder", CoreCommonR.string.webdav_base_path_label, required = false)
        )
        var required = emptyList<Boolean>()
        rule.setContent { required = bigPhoneForm(fields, mapOf("server" to "https://old.example", "user" to " "), null).fields.map { it.required } }
        rule.runOnIdle { assertEquals(listOf(false, true, false), required) }
    }
}
