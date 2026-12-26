package moe.ouom.neriplayer.core.download.storage.root

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import moe.ouom.neriplayer.common.logging.NPLogger

private const val TAG = "DownloadDirectoryGrants"
private const val PREFERENCES = "download_directory_grants"
private const val KEY_DOWNLOAD_ONLY = "download_only"
private const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/**
 * 记住哪些文件夹的权限只有下载在用
 *
 * 系统对同一个文件夹只保留一份权限，下载交回去，本地音乐库就再也读不到那里的歌。
 * 所以只交回这里记着的，没记的一律留着，多留一份没有坏处
 */
object DownloadDirectoryGrants {
    /** 选作下载目录。之前已经有权限的文件夹不记，那份不是这次加的 */
    @Synchronized
    fun take(context: Context, folder: Uri) {
        val alreadyHeld = context.contentResolver.persistedUriPermissions.any { it.uri == folder }
        context.contentResolver.takePersistableUriPermission(folder, READ_WRITE)
        if (!alreadyHeld) update(context) { it + folder.toString() }
    }

    /** 本地音乐库要用这个文件夹，之后换下载目录不能再交回它的权限 */
    @Synchronized
    fun <T> takeForLibrary(context: Context, folder: Uri, take: () -> T): T {
        update(context) { it - folder.toString() }
        return take()
    }

    @Synchronized
    internal fun release(context: Context, folder: String) {
        if (folder !in downloadOnly(context)) {
            NPLogger.i(TAG, "Folder permission kept: not taken by downloads alone")
            return
        }
        runCatching {
            context.contentResolver.releasePersistableUriPermission(folder.toUri(), READ_WRITE)
        }.onFailure { NPLogger.w(TAG, "释放下载目录权限失败: ${it.message}", it) }
        update(context) { it - folder }
    }

    private fun downloadOnly(context: Context): Set<String> =
        preferences(context).getStringSet(KEY_DOWNLOAD_ONLY, null).orEmpty()

    /** 要等写进磁盘：少记一次移除，本地音乐库的权限就可能被交回去 */
    private fun update(context: Context, change: (Set<String>) -> Set<String>) {
        val before = downloadOnly(context)
        val after = change(before)
        if (after != before) preferences(context).edit(commit = true) { putStringSet(KEY_DOWNLOAD_ONLY, after) }
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
