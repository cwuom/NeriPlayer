package moe.ouom.neriplayer.data.local.media.source

import org.junit.After
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock

class LocalMediaHostAccessTest {
    private var previous: LocalMediaHostAccess.Binding? = null

    @Before
    fun clear() {
        previous = LocalMediaHostAccess.replaceForTest(null)
    }

    @After
    fun restore() {
        LocalMediaHostAccess.replaceForTest(previous)
    }

    @Test
    fun `test replacement exposes the new binding and hands back the previous one`() {
        val downloads = mock(LocalMediaDownloadAccess::class.java)
        val covers = mock(LocalMediaCoverAccess::class.java)
        val crashLogs = CrashLogCleanup { false }
        LocalMediaHostAccess.bind(downloads, covers, crashLogs)
        val replacement = LocalMediaHostAccess.Binding(
            mock(LocalMediaDownloadAccess::class.java),
            mock(LocalMediaCoverAccess::class.java),
            CrashLogCleanup { true }
        )

        val bound = LocalMediaHostAccess.replaceForTest(replacement)

        assertSame(downloads, bound?.downloads)
        assertSame(covers, bound?.covers)
        assertSame(crashLogs, bound?.crashLogs)
        assertSame(replacement.downloads, LocalMediaHostAccess.downloads)
        assertSame(replacement.covers, LocalMediaHostAccess.covers)
        assertSame(replacement.crashLogs, LocalMediaHostAccess.crashLogs)
        assertSame(replacement, LocalMediaHostAccess.replaceForTest(null))
        assertThrows(IllegalStateException::class.java) { LocalMediaHostAccess.downloads }
    }
}
