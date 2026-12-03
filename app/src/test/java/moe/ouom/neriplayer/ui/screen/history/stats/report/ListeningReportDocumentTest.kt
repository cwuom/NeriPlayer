package moe.ouom.neriplayer.ui.screen.history.stats.report

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.ZoneOffset
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportRhythm
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS")
class ListeningReportDocumentTest {
    @Test
    fun incompleteAllTimeReportsOmitUnknownDaysAndQualifyKnownDaysInPreviewAndExport() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val report = ListeningReport(
            ListeningReportWindow(PlaybackStatsPeriod.ALL, null, ZoneOffset.UTC),
            listenMs = 3_600_000, playCount = 20, trackCount = 1, activeDays = 0, missingBreakdown = true,
            tracks = emptyList(), artists = emptyList(),
            rhythm = ListeningReportRhythm(0, 180_000, List(7) { 0L }, List(24) { 0L }, null)
        )
        for (knownDays in listOf(0L, 1L)) {
            val document = report.copy(activeDays = knownDays).document(resources)
            for (text in listOf(document.paragraphs.joinToString(" "), document.markdown())) {
                assertTrue(text.contains("Totals include older records"))
                assertTrue(text.contains("20 plays"))
                assertFalse(text.contains("0 active days"))
                assertEquals(knownDays == 1L, text.contains("at least 1 active day"))
            }
        }
    }

    @Test
    fun markdownEscapesTitlesAndPreventsMetadataFromCreatingExtraRows() {
        val document = ListeningReportDocument("听歌月报", "report.md", listOf("共 2 首歌"),
            listOf(ReportSection("Rhythm", listOf("Average per play"), ranked = false),
                ReportSection("Songs", listOf("one|two\n# next", "<artist> [song](url)"))))
        assertEquals(listOf("# 听歌月报", "", "共 2 首歌", "", "## Rhythm", "", "- Average per play", "", "## Songs", "",
            "1. one\\|two \\# next", "2. &lt;artist&gt; \\[song\\]\\(url\\)", ""),
            document.markdown().lines())
    }
}
