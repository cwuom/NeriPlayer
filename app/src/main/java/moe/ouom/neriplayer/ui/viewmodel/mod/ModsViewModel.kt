package moe.ouom.neriplayer.ui.viewmodel.mod

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.ModScriptLoader
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.mod.defaultModGrants
import moe.ouom.neriplayer.ui.viewmodel.feedbackText

/** 模组管理页的全部操作 */
internal class ModsViewModel(
    private val manager: ModManager = AppContainer.mods.manager,
    private val loader: ModScriptLoader = AppContainer.mods.scripts
) : ViewModel() {
    val mods: StateFlow<List<InstalledMod>> = manager.mods

    private val mutablePreview = MutableStateFlow<ModInstallPreview?>(null)

    /** 等待用户确认安装的模组 */
    val preview = mutablePreview.asStateFlow()

    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()

    private val mutableSettings = MutableStateFlow<Map<String, JsonPrimitive>>(emptyMap())
    private var settingsOwner: String? = null
    private var loading: Job? = null

    /** 正在下载的是谁的更新，从链接打开的要读完才知道，为空 */
    private var updating: String? = null

    /** 这次下载期间卸载掉的。下载回来的正好是它，就不能再跳出来问要不要装 */
    private val gone = HashSet<String>()
    private var settingsJob: Job? = null

    /** 当前打开的模组的设置值 */
    val settings = mutableSettings.asStateFlow()

    private val messageQueue = Channel<UiText>(Channel.BUFFERED)
    val messages = messageQueue.receiveAsFlow()

    init {
        viewModelScope.launch {
            manager.agreedOptions.collect { modId ->
                val before = mutableSettings.value
                val saved = manager.settings(modId)
                // 读的工夫里用户又拨动了别的，以刚拨的为准
                if (modId == settingsOwner) mutableSettings.update { now -> now + saved.filterKeys { now[it] == before[it] } }
            }
        }
    }

    fun openFile(uri: Uri) = load { inspect { loader.fromFile(uri) } }

    /** 手机发到电视上的内容，已经整个在内存里 */
    fun openBytes(content: ByteArray) = load { inspect { ModScriptLoader.read(content.inputStream()) } }

    fun openUrl(address: String) = load { inspect { loader.fromUrl(address) } }

    /** 模组包里的说明和各种语言的文字都要读一遍，包大时会卡住界面，放到后台 */
    private suspend fun inspect(read: suspend () -> ModPackage): ModInstallPreview = withContext(Dispatchers.Default) { manager.inspect(read()) }

    /** 更新走和安装一样的确认页，新增的权限和主机在那里标出来 */
    fun checkUpdate(mod: InstalledMod) = load(mod.id) {
        val found = inspect { loader.fromUrl(mod.manifest.updateUrl) }
        when {
            found.manifest.id != mod.id -> throw IOException("the update belongs to ${found.manifest.id}")
            found.isUnchanged -> null.also { messageQueue.send(feedbackText(CoreCommonR.string.mod_update_none)) }
            else -> found
        }
    }

    fun dismissPreview() {
        mutablePreview.value = null
    }

    fun install(preview: ModInstallPreview, grants: Set<ModPermission>) {
        mutablePreview.value = null
        busy {
            val mod = manager.install(preview, grants, ticked = grants - defaultModGrants(preview))
            val outcome = if (mod.halt == null) CoreCommonR.string.mod_installed else CoreCommonR.string.mod_installed_with_error
            messageQueue.send(feedbackText(outcome, mod.manifest.name))
        }
    }

    fun setEnabled(modId: String, enabled: Boolean) {
        viewModelScope.launch { manager.setEnabled(modId, enabled) }
    }

    fun setGranted(modId: String, permission: ModPermission, granted: Boolean) {
        viewModelScope.launch { manager.setGranted(modId, permission, granted) }
    }

    /** 撤销“不再提示” */
    fun askAgain(modId: String, wish: ModWish) = manager.askAgain(modId, wish)

    fun setLxMode(modId: String, mode: LxMode) = manager.setLxMode(modId, mode)

    fun setAssisted(modId: String, assisted: Boolean) = manager.setAssisted(modId, assisted)

    /** 正在下载别的东西时也照样卸载，不能悄悄不做 */
    fun uninstall(modId: String) {
        gone += modId
        if (updating == modId) loading?.cancel()
        busy { manager.uninstall(modId) } ?: viewModelScope.launch { attempt { manager.uninstall(modId) } }
    }

    /** 放弃对自带模组源码的修改 */
    fun restore(mod: InstalledMod) {
        busy {
            manager.restore(mod.id)
            messageQueue.send(feedbackText(CoreCommonR.string.mod_restored, manager.find(mod.id)?.manifest?.name ?: mod.manifest.name))
        }
    }

    /** 很快换到另一个模组时，前一个的设置不能晚到后盖住后一个的 */
    fun loadSettings(modId: String) {
        settingsJob?.cancel()
        mutableSettings.value = emptyMap()
        settingsOwner = modId
        settingsJob = viewModelScope.launch {
            val saved = manager.settings(modId)
            // 还没读完就拨动了某一项时，以刚拨的为准
            mutableSettings.update { saved + it }
        }
    }

    fun setSetting(modId: String, key: String, value: JsonPrimitive) {
        if (modId == settingsOwner) mutableSettings.update { it + (key to value) }
        viewModelScope.launch {
            try {
                manager.setSetting(modId, key, value)
            } catch (error: IOException) {
                NPLogger.w("Mods", "mod setting was not saved", error)
                messageQueue.send(modInstallFailureText(error))
            }
        }
    }

    /** 不想等了。已经读好、等着确认的不受影响 */
    fun cancelLoading() {
        loading?.cancel()
    }

    private fun load(modId: String? = null, read: suspend () -> ModInstallPreview?) {
        loading = busy {
            gone.clear()
            read()?.takeUnless { it.manifest.id in gone }?.let { mutablePreview.value = it }
        } ?: return
        updating = modId
    }

    /** 上一件事还没做完时不做，返回空 */
    private fun busy(action: suspend () -> Unit): Job? {
        if (!mutableBusy.compareAndSet(expect = false, update = true)) return null
        return viewModelScope.launch {
            try {
                attempt(action)
            } finally {
                mutableBusy.value = false
            }
        }
    }

    /** 做不成时告诉用户原因 */
    private suspend fun attempt(action: suspend () -> Unit) = try {
        action()
    } catch (error: IOException) {
        NPLogger.w("Mods", "mod operation failed", error)
        messageQueue.send(modInstallFailureText(error))
    } catch (error: ManifestException) {
        NPLogger.w("Mods", "mod script rejected", error)
        messageQueue.send(modManifestText(error))
    }
}

private const val BYTES_PER_MEGABYTE = 1024 * 1024

private fun modInstallFailureText(error: IOException): UiText =
    if (error is ModScriptLoader.InsecureAddressException) feedbackText(CoreCommonR.string.mod_url_must_be_https)
    else modFailureText(error, CoreCommonR.string.mod_load_failed)

internal fun modManifestText(error: ManifestException): UiText = when (error.problem) {
    ManifestProblem.MissingHeader -> feedbackText(CoreCommonR.string.mod_problem_header)
    ManifestProblem.MissingName -> feedbackText(CoreCommonR.string.mod_problem_name)
    ManifestProblem.InvalidId -> feedbackText(CoreCommonR.string.mod_problem_id, error.detail)
    ManifestProblem.UnsupportedApi -> feedbackText(CoreCommonR.string.mod_problem_api, error.detail)
    ManifestProblem.UnknownPermission -> feedbackText(CoreCommonR.string.mod_problem_permission, error.detail)
    ManifestProblem.InvalidHost -> feedbackText(CoreCommonR.string.mod_problem_host, error.detail)
    ManifestProblem.InvalidSetting -> feedbackText(CoreCommonR.string.mod_problem_setting, error.detail)
    ManifestProblem.InvalidUpdateUrl -> feedbackText(CoreCommonR.string.mod_problem_update, error.detail)
    ManifestProblem.TooLarge -> feedbackText(CoreCommonR.string.mod_problem_size)
    ManifestProblem.PackageTooLarge ->
        feedbackText(CoreCommonR.string.mod_problem_pack_size, ModPackage.MAX_FILES, ModPackage.MAX_TOTAL_BYTES / BYTES_PER_MEGABYTE)
    ManifestProblem.InvalidArchive -> feedbackText(CoreCommonR.string.mod_problem_archive)
    ManifestProblem.MissingEntry -> feedbackText(CoreCommonR.string.mod_problem_entry)
    ManifestProblem.InvalidPath -> feedbackText(CoreCommonR.string.mod_problem_path, error.detail)
    ManifestProblem.InvalidWords -> feedbackText(CoreCommonR.string.mod_problem_words, error.detail)
}
