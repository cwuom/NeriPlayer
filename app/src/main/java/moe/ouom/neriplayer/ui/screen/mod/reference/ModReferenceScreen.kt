package moe.ouom.neriplayer.ui.screen.mod.reference

import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.ModStarter
import moe.ouom.neriplayer.mod.authoring.manual.ApiManual
import moe.ouom.neriplayer.mod.authoring.manual.ApiTopic
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.server.MusicServerDialogSystemBars
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel
import moe.ouom.neriplayer.ui.feedback.startActivityOrShowUnavailable

private const val DOCUMENTATION_URL = "https://github.com/cwuom/NeriPlayer/tree/master/docs/mod"

/** 全部接口和每个接口下面能做什么，从模组页和新建页都能打开，不用联网。挑中一个例子就用它新建模组 */
@Composable
internal fun ModReferenceHost(editor: ModEditorViewModel, onStart: (name: String, code: ModPackage) -> Unit, onClose: () -> Unit) {
    val state = rememberModReferenceState()
    val manual = rememberApiManual(editor)
    val use = remember(onStart, onClose) {
        ModReferenceUse(CoreCommonR.string.mod_reference_use, ApiTopic::runnable) { from, topic ->
            val code = from.build(topic, ModStarter.newId(System.currentTimeMillis())) ?: return@ModReferenceUse
            onClose()
            onStart(topic.entry.name, code)
        }
    }
    Dialog({ if (!state.back()) onClose() }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MusicServerDialogSystemBars()
        ModReferenceScreen(manual, state, use, onClose)
    }
}

/** 说明书有几万字，在后台读，读好之前是空的 */
@Composable
internal fun rememberApiManual(editor: ModEditorViewModel): ApiManual? {
    val manual by produceState<ApiManual?>(null, editor) { value = editor.manual() }
    return manual
}

@Composable
internal fun ModReferenceScreen(manual: ApiManual?, state: ModReferenceState, use: ModReferenceUse, onClose: () -> Unit) = Surface(
    Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background
) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        val page = state.page()
        val group = (page as? ModReferencePage.Group)?.let { shown -> manual?.groups?.firstOrNull { it.name == shown.name } }
        ModReferenceBar(group?.title ?: stringResource(CoreCommonR.string.mod_reference), closes = page == ModReferencePage.Home) {
            if (!state.back()) onClose()
        }
        if (manual != null) ModReferenceBrowser(manual, state, use, embedded = false, Modifier.weight(1f))
    }
}

@Composable
private fun ModReferenceBar(title: String, closes: Boolean, onBack: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically
) {
    val context = LocalContext.current
    HapticIconButton(onBack) {
        Icon(
            if (closes) Icons.Outlined.Close else Icons.AutoMirrored.Outlined.ArrowBack,
            stringResource(if (closes) CoreCommonR.string.action_close else CoreCommonR.string.action_back)
        )
    }
    AnimatedContent(title, Modifier.weight(1f).padding(start = 4.dp), { fadeIn() togetherWith fadeOut() }, label = "mod-reference-title") {
        Text(it, style = MaterialTheme.typography.titleLarge)
    }
    HapticIconButton({ context.startActivityOrShowUnavailable(Intent(Intent.ACTION_VIEW, DOCUMENTATION_URL.toUri())) }) {
        Icon(Icons.Outlined.Public, stringResource(CoreCommonR.string.mod_documentation))
    }
}
