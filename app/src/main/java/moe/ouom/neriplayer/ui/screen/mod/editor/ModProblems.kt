package moe.ouom.neriplayer.ui.screen.mod.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.ScriptProblemKind
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.mod.modPermissionText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import moe.ouom.neriplayer.ui.viewmodel.mod.modManifestText

/** 每一行只标最严重的那个 */
internal fun problemMarks(problems: List<ScriptProblem>): Map<Int, Int> =
    problems.groupBy { it.line - 1 }.mapValues { (_, found) -> found.minOf { it.kind.severity.ordinal } }

/** 光标所在行的问题优先，其次是最严重的 */
internal fun mostRelevant(problems: List<ScriptProblem>, line: Int): ScriptProblem? =
    problems.firstOrNull { it.line == line } ?: problems.minByOrNull { it.kind.severity }

internal fun problemText(problem: ScriptProblem): UiText {
    val detail = problem.detail
    return when (problem.kind) {
        ScriptProblemKind.WidePunctuation -> feedbackText(CoreCommonR.string.mod_check_punctuation, detail)
        ScriptProblemKind.Syntax -> feedbackText(CoreCommonR.string.mod_check_syntax, detail)
        ScriptProblemKind.Manifest -> problem.manifest?.let(::modManifestText) ?: feedbackText(CoreCommonR.string.mod_check_syntax, detail)
        ScriptProblemKind.UnknownCall -> feedbackText(CoreCommonR.string.mod_check_unknown, detail)
        ScriptProblemKind.MissingFile -> feedbackText(CoreCommonR.string.mod_check_file, detail)
        ScriptProblemKind.NotImportable -> feedbackText(CoreCommonR.string.mod_check_import, detail)
        ScriptProblemKind.MissingExport -> feedbackText(CoreCommonR.string.mod_check_export, detail)
        ScriptProblemKind.UnknownText -> feedbackText(CoreCommonR.string.mod_check_text, detail)
        ScriptProblemKind.MissingPermission -> feedbackText(CoreCommonR.string.mod_check_permission, permissionName(detail), detail)
        ScriptProblemKind.MissingHost -> feedbackText(CoreCommonR.string.mod_check_host, detail)
        ScriptProblemKind.UndeclaredSetting -> feedbackText(CoreCommonR.string.mod_check_setting, detail)
        ScriptProblemKind.UnknownTag -> feedbackText(CoreCommonR.string.mod_check_tag, detail)
        ScriptProblemKind.UnusedPermission -> feedbackText(CoreCommonR.string.mod_check_unused, permissionName(detail), detail)
    }
}

private fun permissionName(id: String): Any = ModPermission.find(id)?.let { feedbackText(modPermissionText(it).title) } ?: id

@Composable
private fun severityTint(severity: ScriptProblemKind.Severity): Color = when (severity) {
    ScriptProblemKind.Severity.Error -> MaterialTheme.colorScheme.error
    ScriptProblemKind.Severity.Warning -> MaterialTheme.colorScheme.tertiary
    ScriptProblemKind.Severity.Hint -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun ModProblemsPanel(page: ModEditorPageState) {
    val problems = page.viewModel.code.problems
    if (problems.isEmpty()) return ModPanelNote(stringResource(CoreCommonR.string.mod_problems_none))
    LazyColumn {
        items(problems) { problem ->
            Row(
                Modifier.fillMaxWidth().clickable { page.showLine(problem.line) }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ModSeverityDot(problem.kind.severity)
                Text(problemText(problem).resolve(LocalResources.current), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                ProblemFix(problem, page)
                ModLineNumber(problem.line)
            }
        }
    }
}

/** 底部那一行里的一条问题 */
@Composable
internal fun RowScope.ProblemSummary(problem: ScriptProblem, page: ModEditorPageState) {
    ModSeverityDot(problem.kind.severity)
    Text(
        problemText(problem).resolve(LocalResources.current), Modifier.weight(1f).clickable { page.showLine(problem.line) },
        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis
    )
    ProblemFix(problem, page)
}

@Composable
private fun ProblemFix(problem: ScriptProblem, page: ModEditorPageState) {
    if (problem.fix != null) MiuixSettingsTextButton({ page.fix(problem) }) { Text(stringResource(CoreCommonR.string.mod_check_fix), maxLines = 1) }
}

@Composable
private fun ModSeverityDot(severity: ScriptProblemKind.Severity) =
    Box(Modifier.size(8.dp).background(severityTint(severity), CircleShape))

@Composable
internal fun ModLineNumber(line: Int) = Text(
    ":$line", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant
)
