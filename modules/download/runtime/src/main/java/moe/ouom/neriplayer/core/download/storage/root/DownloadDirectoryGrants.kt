package moe.ouom.neriplayer.core.download.storage.root

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import java.io.IOException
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
    /**
     * 选作下载目录。之前已经有权限的文件夹不记，那份不是这次加的
     *
     * 没能记下来也照样能用：以后只是不交回，多留一份。为此拒绝的话，存储写满的人就换不了目录
     */
    @Synchronized
    fun take(context: Context, folder: Uri) {
        val alreadyHeld = context.contentResolver.persistedUriPermissions.any { it.uri == folder }
        context.contentResolver.takePersistableUriPermission(folder, READ_WRITE)
        if (!alreadyHeld) update(context) { it + folder.toString() }
    }

    /**
     * 本地音乐库要用这个文件夹，之后换下载目录不能再交回它的权限
     *
     * @throws IOException 没能存下来，这时不能告诉音乐库拿到了：重启后换下载目录还是会交回去
     */
    @Synchronized
    fun <T> takeForLibrary(context: Context, folder: Uri, take: () -> T): T {
        if (!update(context) { it - folder.toString() }) throw IOException("Folder permission owner was not saved")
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

    /** 写进磁盘才算数。没写进去就把内存里的也改回来，否则下次会以为已经存好了 */
    private fun update(context: Context, change: (Set<String>) -> Set<String>): Boolean {
        val before = downloadOnly(context)
        val after = change(before)
        val saved = after == before || save(context, after)
        if (!saved) save(context, before)
        return saved
    }

    private fun save(context: Context, folders: Set<String>): Boolean =
        preferences(context).edit().putStringSet(KEY_DOWNLOAD_ONLY, folders).commit()

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
}
