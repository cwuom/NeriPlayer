package moe.ouom.neriplayer.ui.component.mcp

import android.content.res.Configuration
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningMcpPromptTest {
    @Test fun copiedPromptContainsConnectionDetailsAndIsMarkedSensitive() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val address = "http://192.0.2.1:8765/mcp"
        val token = "test-access-token"
        for (locale in listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH)) {
            val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val resources = context.createConfigurationContext(config).resources
            val clip = listeningMcpPromptClip(resources, address, token)
            val lines = clip.getItemAt(0).text.toString().lines()
            assertEquals(1, clip.itemCount)
            assertTrue(lines.any { it.contains("Streamable HTTP") })
            assertTrue(lines.any { it.endsWith(address) })
            assertTrue(lines.any { it.endsWith("Authorization: Bearer $token") })
            assertTrue(lines.any { it.contains("get_listening_stats") && it.contains("days=14") })
            assertTrue(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
        }
    }
}
