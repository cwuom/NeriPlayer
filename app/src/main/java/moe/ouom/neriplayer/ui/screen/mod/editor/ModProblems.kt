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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.mod.editor.files.fileIcon
import moe.ouom.neriplayer.ui.screen.mod.modPermissionText
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import moe.ouom.neriplayer.ui.viewmodel.mod.modManifestText

/** 只标 [file] 里的，每一行只标最严重的那个 */
internal fun problemMarks(problems: List<ScriptProblem>, file: String = PackPaths.ENTRY): Map<Int, Int> =
    problems.filter { it.file == file }.groupBy { it.line - 1 }.mapValues { (_, found) -> found.minOf { it.kind.severity.ordinal } }

/** [file] 里光标所在行的问题优先，其次是最严重的。一样严重时先说正在看的文件 */
internal fun mostRelevant(problems: List<ScriptProblem>, line: Int, file: String = PackPaths.ENTRY): ScriptProblem? =
    problems.firstOrNull { it.line == line && it.file == file } ?: problems.minWithOrNull(compareBy({ it.kind.severity }, { it.file != file }))

/** 问题面板里的一行：几个文件的模组先写是哪个文件 */
internal sealed interface ModProblemRow {
    class File(val path: String, val count: Int) : ModProblemRow
    class Problem(val problem: ScriptProblem) : ModProblemRow
}

/** 正在看的文件排最前 */
internal fun problemRows(problems: List<ScriptProblem>, open: String, isPackage: Boolean): List<ModProblemRow> {
    if (!isPackage) return problems.map(ModProblemRow::Problem)
    val files = problems.groupBy(ScriptProblem::file).toSortedMap(compareBy({ it != open }, { it != PackPaths.ENTRY }, { it }))
    return files.flatMap { (path, found) -> listOf(ModProblemRow.File(path, found.size)) + found.map(ModProblemRow::Problem) }
}

/** `mod.js` 只写行号，别的文件带上路径 */
internal fun placeText(at: ScriptPosition): String = (if (at.file == PackPaths.ENTRY) "" else at.file) + ":${at.line}"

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
internal fun severityTint(severity: ScriptProblemKind.Severity): Color = when (severity) {
    ScriptProblemKind.Severity.Error -> MaterialTheme.colorScheme.error
    ScriptProblemKind.Severity.Warning -> MaterialTheme.colorScheme.tertiary
    ScriptProblemKind.Severity.Hint -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun ModProblemsPanel(page: ModEditorPageState) {
    val problems = page.viewModel.code.problems
    if (problems.isEmpty()) return ModPanelNote(stringResource(CoreCommonR.string.mod_problems_none))
    val files = page.viewModel.files
    val rows = remember(problems, files.open, files.isPackage) { problemRows(problems, files.open, files.isPackage) }
    val fixes = remember(problems) { fixesOf(problems).values.sumOf { it.size } }
    LazyColumn {
        if (fixes > 1) item { ModFixAll(fixes) { page.fixAll(problems) } }
        items(rows) { row ->
            when (row) {
                is ModProblemRow.File -> ModProblemFile(row)
                is ModProblemRow.Problem -> ModProblemLine(row.problem, page)
            }
        }
    }
}

@Composable
private fun ModFixAll(count: Int, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
    MiuixSettingsTextButton(onClick) { Text(stringResource(CoreCommonR.string.mod_check_fix_all, count)) }
}

@Composable
private fun ModProblemFile(row: ModProblemRow.File) = Row(
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp)
) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Icon(fileIcon(row.path), contentDescription = null, Modifier.size(16.dp), tint = tint)
    Text(
        row.path, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.labelLarge, fontFamily = FontFamily.Monospace, color = tint,
        maxLines = 1, overflow = TextOverflow.StartEllipsis
    )
    Text(row.count.toString(), style = MaterialTheme.typography.labelMedium, color = tint)
}

@Composable
private fun ModProblemLine(problem: ScriptProblem, page: ModEditorPageState) = Row(
    Modifier.fillMaxWidth().clickable { page.showAt(problem.at) }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    ModSeverityDot(problem.kind.severity)
    Text(problemText(problem).resolve(LocalResources.current), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    ProblemFix(problem, page)
    ModLineNumber(problem.line)
}

internal val ScriptProblem.at: ScriptPosition get() = ScriptPosition(file, line)

/** 底部那一行里的一条问题 */
@Composable
internal fun RowScope.ProblemSummary(problem: ScriptProblem, page: ModEditorPageState) {
    ModSeverityDot(problem.kind.severity)
    Text(
        problemText(problem).resolve(LocalResources.current), Modifier.weight(1f).clickable { page.showAt(problem.at) },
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
    ":$line", maxLines = 1, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant
)

/** 日志里的位置，点了会打开那个文件 */
@Composable
internal fun ModPlace(at: ScriptPosition) = Text(
    placeText(at), style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant
)
