package moe.ouom.neriplayer.ui.screen.mod.editor

import android.content.ClipboardManager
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
import moe.ouom.neriplayer.mod.authoring.project.extractFiles
import moe.ouom.neriplayer.mod.authoring.extractScript
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingCopy
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.screen.mod.ModSwitchRow
import moe.ouom.neriplayer.ui.screen.mod.editor.files.clipboardText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.util.copyMessageRes
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.viewmodel.mod.isEditable

/** 正在写的代码，放进提示词里让 AI 知道现状。单个脚本是 [source]，几个文件时是 [files]，[open] 是正在看的那个 */
internal class AssistantContext(
    val source: String, val problems: List<String>, val logs: List<String>, val files: Map<String, String> = emptyMap(),
    val others: List<String> = emptyList(), val open: String? = null
) {
    fun task(goal: String, withLogs: Boolean, chinese: Boolean): AssistantTask {
        val place = open?.let { if (chinese) "我正在看 `$it`。" else "I have `$it` open." }
        val whole = if (goal.isBlank()) "" else listOfNotNull(goal.trim(), place).joinToString("\n\n")
        return AssistantTask(whole, source, problems, if (withLogs) logs else emptyList(), files, others)
    }
}

/** 放进提示词的文件，和只写名字的文件。入口和正在看的一定放，其余的先放脚本，加起来太长就不再放 */
internal fun assistantFiles(content: WorkingCopy, open: String): Pair<Map<String, String>, List<String>> {
    val texts = content.paths.filter { !ModCode.isBinary(it) && isEditable(content.text(it).orEmpty()) }
    val ordered = texts.sortedWith(compareBy({ it != PackPaths.ENTRY }, { it != open }, { !PackPaths.isScript(it) }, { it }))
    var left = PROMPT_CHARS
    val shown = LinkedHashMap<String, String>()
    for (path in ordered) {
        val text = content.text(path).orEmpty()
        if (path != PackPaths.ENTRY && path != open && text.length > left) continue
        left -= text.length
        shown[path] = text
    }
    return shown to (content.paths - shown.keys).sorted()
}

/** AI 的回答能变成一个新模组就返回它：一个脚本，或者写着路径的几个文件 */
internal fun packageOf(answer: String): ModPackage? {
    val files = extractFiles(answer)
    if (files.keys.size < 2 || PackPaths.ENTRY !in files) return extractScript(answer)?.let(ModPackage::ofScript)
    return try {
        ModPackage.of(files.mapValues { it.value.toByteArray() })
    } catch (error: ManifestException) {
        NPLogger.w("ModEditor", "the answer is not a package", error)
        null
    }
}

@Composable
internal fun ModAssistantDialog(page: ModEditorPageState, onDismiss: () -> Unit) {
    val resources = LocalResources.current
    val context = remember { page.assistantContext(resources) }
    ModAssistantDialog(context, page::receiveAnswer, onDismiss)
}

private fun ModEditorPageState.assistantContext(resources: Resources): AssistantContext {
    val logs = viewModel.session.value?.modId?.let(AppContainer.mods.manager.logs::of).orEmpty()
    val desk = viewModel.files
    val problems = viewModel.code.problems.map { "${placeText(it.at).removePrefix(":")}: ${problemText(it).resolve(resources)}" }
    val lines = logs.takeLast(MAX_LOG_LINES).map(::modLogText)
    if (!desk.isPackage) return AssistantContext(desk.content.script, problems, lines)
    val (files, others) = assistantFiles(desk.content, desk.open)
    return AssistantContext("", problems, lines, files, others, desk.open)
}

/**
 * 不需要联网也不需要账号：把提示词复制给用户自己在用的 AI，再把回答粘贴回来
 *
 * 粘贴进来的只是文字，要等用户保存、同意权限以后才会运行
 */
@Composable
internal fun ModAssistantDialog(context: AssistantContext?, onAnswer: (String) -> Boolean, onDismiss: () -> Unit) {
    var goal by rememberSaveable { mutableStateOf("") }
    var withLogs by rememberSaveable { mutableStateOf(context?.logs?.isNotEmpty() == true) }
    val copy = rememberPromptCopier()
    val paste = rememberAnswerPaster { answer -> onAnswer(answer).also { if (it) onDismiss() } }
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
            MiuixSettingsButton({ copy { chinese -> context?.task(goal, withLogs, chinese) ?: AssistantTask(goal.trim()) } }) { Text(stringResource(CoreCommonR.string.mod_assistant_copy)) }
        },
        dismissButton = { MiuixSettingsTextButton(paste) { Text(stringResource(CoreCommonR.string.mod_assistant_paste)) } }
    )
}

@Composable
private fun rememberPromptCopier(): ((chinese: Boolean) -> AssistantTask) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    return { task ->
        scope.launch {
            val authoring = AppContainer.mods.authoring
            val text = withContext(Dispatchers.IO) { authoring.prompt().build(task(authoring.chinese), authoring.example()) }
            val copied = context.getSystemService(ClipboardManager::class.java)?.copyPlainTextSafely("mod_prompt", text)
            copied?.let { AppFeedback.show(context, resources.getString(it.copyMessageRes())) }
        }
    }
}

/** [onAnswer] 收到剪贴板里的全部文字，里面没有代码时返回 false */
@Composable
internal fun rememberAnswerPaster(onAnswer: (String) -> Boolean): () -> Unit {
    val context = LocalContext.current
    val missing = stringResource(CoreCommonR.string.mod_assistant_nothing)
    return {
        if (clipboardText(context)?.let(onAnswer) != true) AppFeedback.show(context, missing)
    }
}

/** 存成文件，发给别人或者拿到电脑上接着写 */
@Composable
internal fun rememberModExporter(page: ModEditorPageState): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val done = stringResource(CoreCommonR.string.mod_export_done)
    val failed = stringResource(CoreCommonR.string.mod_export_failed)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/javascript")) { uri ->
        val source = page.viewModel.files.content.script
        if (uri != null) scope.launch {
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

/** 接口资料本身已经很长，代码再多聊天窗口就收不下了 */
private const val PROMPT_CHARS = 80_000
