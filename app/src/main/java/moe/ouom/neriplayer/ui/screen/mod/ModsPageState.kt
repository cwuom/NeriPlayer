package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionCard
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel

internal enum class ModDialog { Url, Uninstall, Logs, Trace, Login, Files, Export }

/** 应用被系统回收以后回来，还停在原来的页面和弹窗上。网页登录的结果要交给开着的登录窗口，它不能就这样没了 */
internal class ModsPagePlace(
    val selected: MutableState<String?>, val reading: MutableState<Boolean>,
    val dialog: MutableState<ModDialog?>, val script: MutableState<String?>
)

@Composable
internal fun rememberModsPagePlace() = ModsPagePlace(
    selected = rememberSaveable { mutableStateOf<String?>(null) }, reading = rememberSaveable { mutableStateOf(false) },
    dialog = rememberSaveable { mutableStateOf<ModDialog?>(null) }, script = rememberSaveable { mutableStateOf<String?>(null) }
)

/** 列表页和详情页共用。弹窗画在列表外面，滚动时不会跟着列表项消失 */
@Stable
internal class ModsPageState(
    val viewModel: ModsViewModel,
    val editor: ModEditorViewModel,
    val create: ModCreateViewModel,
    place: ModsPagePlace,
    mods: State<List<InstalledMod>>,
    settings: State<Map<String, JsonPrimitive>>,
    busy: State<Boolean>
) {
    var selectedId by place.selected

    /** 打开了接口大全 */
    var readingReference by place.reading
    val mods by mods
    val settings by settings
    val busy by busy
    var dialog by place.dialog
    var urlDraft by mutableStateOf("")
    val selectedMod: InstalledMod? get() = mods.firstOrNull { it.id == selectedId }

    /** 打开了操作面板的洛雪脚本 */
    var scriptId by place.script
    val script: InstalledMod? get() = scriptId?.let { id -> mods.firstOrNull { it.id == id } }

    /** 日志、卸载这些弹窗针对的模组：面板开着时是面板里的脚本，否则是当前页面的模组 */
    val dialogMod: InstalledMod? get() = script ?: selectedMod

    fun createMod() {
        editor.refreshUnfinished()
        create.show()
    }

    fun askForUrl(address: String = "") {
        urlDraft = address
        dialog = ModDialog.Url
    }
}

@Composable
internal fun rememberModsPageState(activePage: SettingsPage?): ModsPageState {
    val viewModel: ModsViewModel = viewModel { ModsViewModel() }
    val editor: ModEditorViewModel = viewModel { ModEditorViewModel() }
    val create: ModCreateViewModel = viewModel { ModCreateViewModel() }
    val place = rememberModsPagePlace()
    val mods = viewModel.mods.collectAsStateWithLifecycle()
    val settings = viewModel.settings.collectAsState()
    val busy = viewModel.busy.collectAsState()
    val state = remember(viewModel, editor, create) { ModsPageState(viewModel, editor, create, place, mods, settings, busy) }
    if (activePage == SettingsPage.Mods || activePage == SettingsPage.ModDetail) {
        val context = LocalContext.current
        val resources = LocalResources.current
        LaunchedEffect(viewModel, context, resources) {
            viewModel.messages.collect { AppFeedback.show(context, it.resolve(resources)) }
        }
        LaunchedEffect(editor, context, resources) {
            editor.messages.collect { AppFeedback.show(context, it.resolve(resources)) }
        }
        LaunchedEffect(viewModel, state.selectedId) { state.selectedId?.let(viewModel::loadSettings) }
    }
    return state
}

internal fun modPageItems(state: ModsPageState): Map<SettingsPage, LazyListScope.() -> Unit> = mapOf(
    SettingsPage.Mods to { modListPageItems(state) },
    SettingsPage.ModDetail to { modDetailPageItems(state) }
)

/** 模组改不到这些卡片里的文字，权限说明必须是应用自己写的 */
internal fun LazyListScope.modCard(key: String, content: @Composable LazyItemScope.() -> Unit) = item(key = "mods:$key") {
    OriginalAppText { MiuixSettingsSectionCard { content() } }
}
