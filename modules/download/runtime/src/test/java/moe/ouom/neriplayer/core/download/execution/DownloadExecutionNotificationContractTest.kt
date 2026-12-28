package moe.ouom.neriplayer.core.download.execution

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadExecutionNotificationContractTest {
    @Test
    fun `notification content is user facing in every locale`() {
        val contentPattern = Regex(
            """<string name="download_execution_notification_content">([^<]*)</string>"""
        )
        notificationResourcePaths().forEach { path ->
            val content = contentPattern.find(source(path))?.groupValues?.get(1)
                ?: error("notification content is missing from $path")
            require(content.isNotBlank()) {
                "notification content is missing from $path"
            }
            assertFalse(content.contains("%"))
            assertFalse(content.contains("operation", ignoreCase = true))
            assertFalse(content.contains("download-pump", ignoreCase = true))
        }
    }

    @Test
    fun `notification progress resources expose counts and current song details`() {
        notificationResourcePaths().forEach { path ->
            val content = source(path)
            assertTrue(content.contains("download_execution_notification_progress"))
            assertTrue(content.contains("download_execution_notification_progress_with_percentage"))
            assertTrue(content.contains("download_execution_notification_current_detail"))
            assertTrue(content.contains("download_execution_notification_current_unknown"))
        }
    }

    private fun notificationResourcePaths(): List<String> = listOf(
        "modules/common/src/main/res/values/strings_downloads.xml",
        "modules/common/src/main/res/values-zh/strings_downloads.xml"
    )

    private fun source(path: String): String {
        var directory = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(directory, path)
            if (candidate.isFile) return candidate.readText()
            directory = directory.parentFile ?: return@repeat
        }
        error("project source file not found: $path")
    }
}
