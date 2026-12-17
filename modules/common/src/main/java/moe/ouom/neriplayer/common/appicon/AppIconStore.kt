package moe.ouom.neriplayer.common.appicon

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.DrawableRes
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.ouom.neriplayer.common.R
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.IOException

/**
 * 当前的应用图标
 *
 * @property preset 桌面入口使用的内置图标，桌面只认安装包里的资源，所以选了自选图片时它仍然生效
 * @property customImage 用户导入过的图片，切回内置图标后保留，方便再切回来
 * @property useCustomImage 应用内、通知、小组件等位置是否改用 [customImage]
 */
data class AppIconSelection(
    val preset: AppIconPreset = AppIconPreset.CLASSIC,
    val customImage: File? = null,
    val useCustomImage: Boolean = false
) {
    val activeCustomImage: File? get() = customImage.takeIf { useCustomImage }

    /** 沿用安装包默认图标，各处不需要覆盖系统给出的图标 */
    val isClassic: Boolean get() = activeCustomImage == null && preset == AppIconPreset.CLASSIC

    /** 照片压成单色只剩一个方块，自选图片时通知栏改用中性的音符 */
    @get:DrawableRes
    val notificationIconRes: Int
        get() = if (activeCustomImage != null) R.drawable.ic_notification_minimal else preset.notificationIconRes
}

/**
 * 图标选择的唯一来源
 *
 * 桌面入口的启停状态和图片文件都只属于本机，所以不进可导出的设置。小组件和通知会在没有界面的进程里
 * 取图标，这里用 SharedPreferences 保证同步可读
 */
object AppIconStore {
    private const val PREFERENCES = "app_icon"
    private const val KEY_PRESET = "preset"
    private const val KEY_CUSTOM_IMAGE = "custom_image"
    private const val KEY_USE_CUSTOM_IMAGE = "use_custom_image"
    private const val IMAGE_DIRECTORY = "app_icon"

    private val selectionState = MutableStateFlow(AppIconSelection())

    /** 草稿转正、记录选择和清理旧图片要作为一个整体，单独加锁，免得写文件时挡住主线程读选择 */
    private val imageLock = Any()

    @Volatile
    private var loaded = false

    fun selection(context: Context): StateFlow<AppIconSelection> {
        if (!loaded) load(context)
        return selectionState.asStateFlow()
    }

    fun current(context: Context): AppIconSelection = selection(context).value

    @DrawableRes
    fun notificationIconRes(context: Context): Int = current(context).notificationIconRes

    @Synchronized
    fun selectPreset(context: Context, preset: AppIconPreset) {
        val next = current(context).copy(preset = preset, useCustomImage = false)
        preferences(context).edit { put(next) }
        publish(next)
    }

    /** 重新使用之前导入的图片，没有导入过时不生效 */
    @Throws(IOException::class)
    fun selectCustomImage(context: Context) {
        commit(context) { it.copy(useCustomImage = it.customImage != null) }
    }

    /** [write] 把图片写成草稿，当前选择不变。草稿放在缓存目录，没有用上又没来得及删的由系统回收 */
    fun stageCustomImage(context: Context, write: (File) -> Unit): File {
        val directory = File(context.applicationContext.cacheDir, IMAGE_DIRECTORY).apply { mkdirs() }
        // 每次换名，让按文件缓存的图片和状态比较都能看出变化
        val staged = File.createTempFile("custom_", ".jpg", directory)
        try {
            write(staged)
        } catch (error: Exception) {
            staged.delete()
            throw error
        }
        return staged
    }

    /**
     * 启用草稿，没有写成时草稿和原来的选择都保留，可以再试一次
     *
     * 选择写进磁盘以后才删旧图片，中途退出也不会让记录指向已经删掉的文件
     */
    @Throws(IOException::class)
    fun useStagedImage(context: Context, staged: File) {
        synchronized(imageLock) {
            val directory = imageDirectory(context).apply { mkdirs() }
            val target = File(directory, staged.name)
            // 面板重建前发起的那次可能已经做完，再复制一遍会弄坏正在用的图片
            if (current(context).customImage == target) return selectCustomImage(context)
            try {
                staged.copyTo(target, overwrite = true)
                commit(context) { it.copy(customImage = target, useCustomImage = true) }
            } catch (error: IOException) {
                target.delete()
                throw error
            }
            staged.delete()
            directory.listFiles()?.filter { it != target }?.forEach(File::delete)
        }
    }

    /** 测试之间丢掉内存里的状态，下一次读取重新走偏好设置 */
    @VisibleForTesting
    @Synchronized
    fun resetForTesting() {
        loaded = false
        selectionState.value = AppIconSelection()
    }

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        selectionState.value = read(context)
        loaded = true
    }

    /** 写进磁盘以后才公开新的选择，否则界面显示已更换，重启又变回去 */
    @Synchronized
    private fun commit(context: Context, transform: (AppIconSelection) -> AppIconSelection) {
        val next = transform(current(context))
        val editor = preferences(context).edit()
        editor.put(next)
        if (!editor.commit()) throw IOException("App icon selection was not saved")
        publish(next)
    }

    private fun SharedPreferences.Editor.put(selection: AppIconSelection) {
        putString(KEY_PRESET, selection.preset.id)
        putString(KEY_CUSTOM_IMAGE, selection.customImage?.name)
        putBoolean(KEY_USE_CUSTOM_IMAGE, selection.useCustomImage)
    }

    private fun publish(selection: AppIconSelection) {
        selectionState.value = selection
        NPLogger.i("AppIconStore", "App icon selected: preset=${selection.preset.id}, custom=${selection.useCustomImage}")
    }

    private fun read(context: Context): AppIconSelection {
        val preferences = preferences(context)
        val image = preferences.getString(KEY_CUSTOM_IMAGE, null)
            ?.let { File(imageDirectory(context), it) }
            ?.takeIf(File::isFile)
        return AppIconSelection(
            preset = AppIconPreset.fromId(preferences.getString(KEY_PRESET, null)),
            customImage = image,
            useCustomImage = image != null && preferences.getBoolean(KEY_USE_CUSTOM_IMAGE, false)
        )
    }

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private fun imageDirectory(context: Context): File =
        File(context.applicationContext.filesDir, IMAGE_DIRECTORY)
}
