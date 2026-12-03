package moe.ouom.neriplayer.ui.screen.history.stats.report

import org.junit.Assert.assertEquals
import org.junit.Test

class ListeningReportDocumentTest {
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
