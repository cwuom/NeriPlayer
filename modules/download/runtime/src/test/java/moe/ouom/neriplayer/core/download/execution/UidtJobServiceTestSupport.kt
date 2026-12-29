package moe.ouom.neriplayer.core.download.execution

import android.app.job.JobParameters
import android.content.Context
import android.os.PersistableBundle
import androidx.work.WorkManager
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.uidt.UidtDownloadJobService
import org.mockito.Mockito
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.Mockito.mock
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

internal fun uidtParameters(id: Int): JobParameters {
    val params = mock(JobParameters::class.java)
    Mockito.`when`(params.jobId).thenReturn(id)
    Mockito.`when`(params.stopReason).thenReturn(JobParameters.STOP_REASON_USER)
    Mockito.`when`(params.extras).thenReturn(PersistableBundle().apply {
        putString(UidtDownloadJobService.OPERATION_ID_KEY, "track-$id")
    })
    return params
}

@Implements(value = DownloadExecutionHosts::class, isInAndroidSdk = false)
class UidtHostProvider {
    @Implementation
    fun getDefault(): DownloadExecutionHost = checkNotNull(host)

    companion object {
        var host: DownloadExecutionHost? = null
    }
}

@Implements(value = WorkManager.Companion::class, isInAndroidSdk = false)
class UidtWorkManagerProvider {
    @Implementation
    fun getInstance(context: Context): WorkManager {
        check(context === context.applicationContext)
        return work
    }

    companion object {
        private var current: WorkManager? = null
        val work: WorkManager
            get() = current ?: mock(WorkManager::class.java, RETURNS_DEEP_STUBS).also { current = it }

        fun reset() {
            current = null
        }
    }
}
