package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@RunWith(AndroidJUnit4::class)
class PlaylistSourceSyncWorkerTest {
    @Test
    fun `a network that stays down is retried twice and then left until the next period`() = runTest {
        assertEquals(listOf(Result.retry(), Result.retry(), Result.success()), runAttempts { false })
        assertEquals(listOf(Result.retry(), Result.retry(), Result.success()), runAttempts { throw IOException("offline") })
    }

    @Test
    fun `a finished sync is not run again before the next period`() = runTest {
        assertEquals(listOf(Result.success(), Result.success(), Result.success()), runAttempts { true })
    }

    @Test
    fun `only the attempts after the first one are retries`() = runTest {
        val retries = mutableListOf<Boolean>()
        runAttempts { isRetry ->
            retries += isRetry
            false
        }
        assertEquals(listOf(false, true, true), retries)
    }

    private suspend fun runAttempts(sync: (isRetry: Boolean) -> Boolean): List<Result> {
        PlaylistSourceSyncWorkHosts.bind(object : PlaylistSourceSyncWorkHost {
            override suspend fun runPeriodicSync(isRetry: Boolean): Boolean = sync(isRetry)
        })
        val context = ApplicationProvider.getApplicationContext<Context>()
        return (0..2).map { attempt ->
            val parameters = mock(WorkerParameters::class.java)
            `when`(parameters.runAttemptCount).thenReturn(attempt)
            PlaylistSourceSyncWorker(context, parameters).doWork()
        }
    }
}
