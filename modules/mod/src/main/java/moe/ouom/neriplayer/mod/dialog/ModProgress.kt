package moe.ouom.neriplayer.mod.dialog

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.mod.manifest.ModManifest

/** 模组正在做的一件事，由应用画成进度弹窗。界面只跟着 [step] 变，更新得再勤也不会排队 */
class ModProgress(
    val title: String, val icon: ModDialogIcon?, val cancel: String, val owner: ModManifest, first: ModProgressStep
) {
    private val steps = MutableStateFlow(first)
    val step: StateFlow<ModProgressStep> = steps.asStateFlow()

    internal fun change(next: (ModProgressStep) -> ModProgressStep) = steps.update(next)

    internal companion object {
        const val MAX_MESSAGE_CHARS = 200
    }
}

/** [value] 从 0 到 1，不知道还要多久时为空 */
data class ModProgressStep(val value: Float?, val message: String)
