package moe.ouom.neriplayer.data.local.refresh

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal class AndroidLocalLibraryStorage(private val context: Context) : LocalLibraryStorage {
    private val privateRoots by lazy {
        val externalRoots = context.getExternalFilesDirs(null).filterNotNull().mapNotNull(File::getParentFile)
        (externalRoots + context.dataDir).map { it.absolutePath }
    }

    override fun canReadAudio(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    override fun canReadTree(treeUri: String): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() == treeUri }

    override fun trustsFilePaths(): Boolean = Build.VERSION.SDK_INT != Build.VERSION_CODES.Q

    override fun exists(path: String): Boolean = File(path).exists()

    override fun canOpen(path: String): Boolean = try {
        File(path).inputStream().close()
        true
    } catch (_: IOException) {
        false
    }

    override fun isAppPrivate(path: String): Boolean = privateRoots.any { path.startsWith("$it/") }

    override fun isRestricted(path: String): Boolean = RESTRICTED_DIRECTORIES.any { it in path }

    override fun isVolumeMounted(path: String): Boolean =
        path.startsWith("${context.dataDir.absolutePath}/") ||
            Environment.getExternalStorageState(File(path)) in MOUNTED_STATES

    override fun mountedVolumes(): Set<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.getExternalVolumeNames(context) else emptySet()

    override fun openContent(reference: String): LocalLibraryFileState = try {
        context.contentResolver.openAssetFileDescriptor(reference.toUri(), "r")?.use {
            LocalLibraryFileState.PRESENT
        } ?: LocalLibraryFileState.UNKNOWN
    } catch (_: FileNotFoundException) {
        LocalLibraryFileState.MISSING
    } catch (_: Exception) {
        // 授权失效、提供方崩溃都不能说明文件不存在
        LocalLibraryFileState.UNKNOWN
    }

    override fun isMediaStoreReference(reference: String): Boolean =
        reference.toUri().authority.equals(MediaStore.AUTHORITY, ignoreCase = true)

    private companion object {
        val MOUNTED_STATES = setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
        val RESTRICTED_DIRECTORIES = listOf("/Android/data/", "/Android/obb/")
    }
}
