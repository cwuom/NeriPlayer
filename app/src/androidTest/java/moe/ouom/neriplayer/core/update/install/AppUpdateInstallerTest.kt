package moe.ouom.neriplayer.core.update.install

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.update.AppUpdateDownload
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.delta.ApkDeltaPatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppUpdateInstallerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val installer = AppUpdateInstaller(context)

    @Test
    fun retryTargetsSystemInstallerWithReadOnlyAccessToOwnApk() = runBlocking {
        withCachedApk(context.applicationInfo.sourceDir) { apk, expected ->
            val intent = checkNotNull(installer.prepareApkIntent(apk, expected))
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("application/vnd.android.package-archive", intent.type)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
            assertTrue(intent.getBooleanExtra(Intent.EXTRA_RETURN_RESULT, false))
            val uri = checkNotNull(intent.data)
            assertEquals("content", uri.scheme)
            assertEquals("${context.packageName}.fileprovider", uri.authority)
            context.contentResolver.openFileDescriptor(uri, "r").use {
                assertEquals(apk.length(), checkNotNull(it).statSize)
            }
            val handler = checkNotNull(context.packageManager.resolveActivity(intent, 0)).activityInfo
            assertEquals(handler.packageName, intent.`package`)
            assertTrue(handler.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0)
            assertEquals(
                PackageManager.PERMISSION_GRANTED,
                context.packageManager.checkPermission(Manifest.permission.INSTALL_PACKAGES, handler.packageName)
            )

            assertRejected(apk, expected.copy(sha256 = "0".repeat(64)))
        }
    }

    @Test
    fun retryRejectsAnotherPackageEvenWithMatchingDigest() = runBlocking {
        withCachedApk(instrumentation.context.applicationInfo.sourceDir) { apk, expected ->
            assertRejected(apk, expected)
        }
    }

    private suspend fun assertRejected(apk: File, expected: AppUpdateDownload) {
        val failure = runCatching { installer.prepareApkIntent(apk, expected) }.exceptionOrNull()
        assertEquals(AppUpdateError.Verification, (failure as? AppUpdateException)?.error)
    }

    private suspend fun withCachedApk(source: String, test: suspend (File, AppUpdateDownload) -> Unit) {
        val directory = File(context.cacheDir, "app-update").apply { mkdirs() }
        val apk = File.createTempFile("test-", ".apk", directory)
        try {
            File(source).copyTo(apk, overwrite = true)
            test(apk, AppUpdateDownload(apk.name, "", apk.length(), ApkDeltaPatcher.sha256(apk)))
        } finally {
            apk.delete()
        }
    }
}
