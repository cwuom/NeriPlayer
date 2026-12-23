package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.manual.ApiTopic
import moe.ouom.neriplayer.ui.screen.mod.reference.ModReferenceBrowser
import moe.ouom.neriplayer.ui.screen.mod.reference.ModReferenceUse
import moe.ouom.neriplayer.ui.screen.mod.reference.rememberApiManual
import moe.ouom.neriplayer.ui.screen.mod.reference.rememberModReferenceState

/** 不用离开编辑器就能查全部接口，例子直接插到光标的位置 */
@Composable
internal fun ModReferencePanel(page: ModEditorPageState) {
    val manual = rememberApiManual(page.viewModel) ?: return
    val use = remember(page) {
        ModReferenceUse(CoreCommonR.string.mod_reference_insert, ApiTopic::isCode) { _, topic -> page.view?.insert(topic.code) }
    }
    ModReferenceBrowser(manual, rememberModReferenceState(), use, embedded = true, Modifier.fillMaxSize())
}
