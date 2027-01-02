package moe.ouom.neriplayer.ui.screen.debug

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialTake
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialTakeFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class SpatialTakesExportTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val folder = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "music")
    private val files = SpatialTake.entries.map { SpatialTakeFile(it, byteArrayOf(it.ordinal.toByte())) }

    @Test
    fun `the page says how it went`() {
        val gate = CompletableDeferred<TakesResult>()
        val asked = mutableListOf<Uri>()
        show(folder) { asked += it; gate.await() }
        composeRule.onNodeWithText(text(R.string.debug_spatial_takes_desc)).assertExists()
        composeRule.onNodeWithText(text(R.string.debug_spatial_takes_start)).performClick()
        composeRule.onNodeWithText(text(R.string.debug_spatial_takes_running)).assertIsNotEnabled()

        composeRule.runOnIdle { gate.complete(TakesResult.SAVED) }
        composeRule.onNodeWithText(text(R.string.debug_spatial_takes_saved)).assertExists()
        assertEquals(listOf(folder), asked)
    }

    @Test
    fun `nothing starts when no folder is picked`() {
        show(null) { error("nobody picked a folder") }
        composeRule.onNodeWithText(text(R.string.debug_spatial_takes_start)).performClick()
        composeRule.onNodeWithText(text(R.string.debug_spatial_takes_start)).assertExists()
    }

    @Test
    fun `three files are named after the song`() = runTest {
        val provider = FolderProvider().also { register(it) }
        val written = List(3) { ByteArrayOutputStream() }
        written.forEachIndexed { at, output ->
            shadowOf(application.contentResolver).registerOutputStream(DocumentsContract.buildDocumentUriUsingTree(folder, "new-$at"), output)
        }
        assertTrue(saveTakes(application.contentResolver, folder, "AC/DC: live?", files))
        assertEquals(listOf("AC-DC- live - A original.wav", "AC-DC- live - B placed.wav", "AC-DC- live - C placed + room.wav"), provider.names)
        assertEquals(listOf(0, 1, 2), written.map { it.toByteArray().single().toInt() })
    }

    @Test
    fun `a folder that is gone is reported`() = runTest {
        register(FolderProvider(gone = true))
        assertFalse(saveTakes(application.contentResolver, folder, "", files))
    }

    private fun register(provider: ContentProvider) {
        provider.attachInfo(application, ProviderInfo().apply { authority = AUTHORITY })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider)
    }

    private fun text(id: Int) = application.getString(id)

    private fun show(picked: Uri?, export: suspend (Uri) -> TakesResult) {
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    dispatchResult(requestCode, picked)
                }
            }
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { MaterialTheme { TakesSection(export) } }
        }
    }

    /** 只会新建文件的文件夹 */
    private class FolderProvider(private val gone: Boolean = false) : ContentProvider() {
        val names = mutableListOf<String>()

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            if (gone) throw IllegalArgumentException("no such folder")
            val parent = checkNotNull(extras?.getParcelable("uri", Uri::class.java))
            names += checkNotNull(extras?.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME))
            return Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(parent, "new-${names.size - 1}")) }
        }

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
        override fun getType(uri: Uri) = null
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private companion object {
        const val AUTHORITY = "takes.test"
    }
}
