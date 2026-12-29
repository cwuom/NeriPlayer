package moe.ouom.neriplayer.core.download.execution

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.recovery.loadExplicitDownloadResumeCandidates
import moe.ouom.neriplayer.core.download.presentation.ExplicitDownloadResumeCandidate
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class ExplicitDownloadResumeCandidatesTest {
    @Test
    @Config(sdk = [28, 33])
    fun `before android 14 nothing waits to be resumed by hand and the queue is not read`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertEquals(emptyList<ExplicitDownloadResumeCandidate>(), loadExplicitDownloadResumeCandidates(context))

        assertFalse(context.getDatabasePath(NeriUserDataDatabase.DATABASE_NAME).exists())
    }
}
