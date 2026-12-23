package moe.ouom.neriplayer.ui.screen.mod.editor

import android.content.ClipboardManager
import android.content.Context
import android.content.res.Resources
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.authoring.AssistantTask
import moe.ouom.neriplayer.mod.authoring.extractScript
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.screen.mod.ModSwitchRow
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.util.copyMessageRes
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely

/** 正在写的代码，放进提示词里让 AI 知道现状 */
internal class AssistantContext(val source: String, val problems: List<String>, val logs: List<String>)

@Composable
internal fun ModAssistantDialog(page: ModEditorPageState, onDismiss: () -> Unit) {
    val resources = LocalResources.current
    val context = remember { page.assistantContext(resources) }
    ModAssistantDialog(context, page::replaceAll, onDismiss)
}

private fun ModEditorPageState.assistantContext(resources: Resources): AssistantContext {
    val logs = viewModel.session.value?.modId?.let(AppContainer.mods.manager.logs::of).orEmpty()
    return AssistantContext(
        source = view?.source.orEmpty(),
        problems = viewModel.code.problems.map { "${it.line}: ${problemText(it).resolve(resources)}" },
        logs = logs.takeLast(MAX_LOG_LINES).map(::modLogText)
    )
}

/**
 * 不需要联网也不需要账号：把提示词复制给用户自己在用的 AI，再把回答粘贴回来
 *
 * 粘贴进来的只是文字，要等用户保存、同意权限以后才会运行
 */
@Composable
internal fun ModAssistantDialog(context: AssistantContext?, onAnswer: (String) -> Unit, onDismiss: () -> Unit) {
    var goal by rememberSaveable { mutableStateOf("") }
    var withLogs by rememberSaveable { mutableStateOf(context?.logs?.isNotEmpty() == true) }
    val copy = rememberPromptCopier()
    val paste = rememberAnswerPaster { source ->
        onAnswer(source)
        onDismiss()
    }
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.mod_editor_assistant)) },
        text = {
            MiuixSettingsDialogContent {
                Text(stringResource(CoreCommonR.string.mod_assistant_desc), style = MaterialTheme.typography.bodyMedium)
                MiuixSettingsTextField(
                    goal, { goal = it }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
                    placeholder = { Text(stringResource(CoreCommonR.string.mod_assistant_goal)) }
                )
                if (!context?.logs.isNullOrEmpty()) ModSwitchRow(stringResource(CoreCommonR.string.mod_assistant_logs), "", withLogs) { withLogs = it }
            }
        },
        confirmButton = {
            MiuixSettingsButton({
                val logs = if (withLogs) context?.logs.orEmpty() else emptyList()
                copy(AssistantTask(goal.trim(), context?.source.orEmpty(), context?.problems.orEmpty(), logs))
            }) { Text(stringResource(CoreCommonR.string.mod_assistant_copy)) }
        },
        dismissButton = { MiuixSettingsTextButton(paste) { Text(stringResource(CoreCommonR.string.mod_assistant_paste)) } }
    )
}

@Composable
private fun rememberPromptCopier(): (AssistantTask) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    return { task ->
        scope.launch {
            val authoring = AppContainer.mods.authoring
            val text = withContext(Dispatchers.IO) { authoring.prompt().build(task, authoring.example()) }
            val copied = context.getSystemService(ClipboardManager::class.java)?.copyPlainTextSafely("mod_prompt", text)
            copied?.let { AppFeedback.show(context, resources.getString(it.copyMessageRes())) }
        }
    }
}

@Composable
internal fun rememberAnswerPaster(onScript: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val missing = stringResource(CoreCommonR.string.mod_assistant_nothing)
    return {
        val script = clipboardText(context)?.let(::extractScript)
        if (script == null) AppFeedback.show(context, missing) else onScript(script)
    }
}

private fun clipboardText(context: Context): String? =
    context.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

/** 存成文件，发给别人或者拿到电脑上接着写 */
@Composable
internal fun rememberModExporter(page: ModEditorPageState): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val done = stringResource(CoreCommonR.string.mod_export_done)
    val failed = stringResource(CoreCommonR.string.mod_export_failed)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/javascript")) { uri ->
        val source = page.view?.source
        if (uri != null && source != null) scope.launch {
            val written = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(source.toByteArray()) } != null
                } catch (error: IOException) {
                    NPLogger.w("ModEditor", "export failed", error)
                    false
                }
            }
            AppFeedback.show(context, if (written) done else failed)
        }
    }
    return { picker.launchOrShowUnavailable(context, "${page.viewModel.session.value?.name.orEmpty().ifEmpty { "mod" }}.js") }
}

private const val MAX_LOG_LINES = 40
