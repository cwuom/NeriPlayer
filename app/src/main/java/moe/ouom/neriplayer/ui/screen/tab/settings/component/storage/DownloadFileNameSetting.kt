package moe.ouom.neriplayer.ui.screen.tab.settings.component.storage

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.naming.DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
import moe.ouom.neriplayer.core.download.naming.normalizeDownloadFileNameTemplate
import moe.ouom.neriplayer.core.download.naming.renderManagedDownloadBaseName
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsMetadata
import moe.ouom.neriplayer.ui.component.control.AssistChip
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingChevron
import moe.ouom.neriplayer.ui.screen.tab.settings.component.SettingIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextField
import moe.ouom.neriplayer.ui.settings.AutoSettingsListItem

private val DOWNLOAD_FILE_NAME_PLACEHOLDERS = listOf(
    "%title%",
    "%artist%",
    "%album%",
    "%source%",
    "%id%",
    "%audioId%",
    "%subAudioId%",
    "%hash%"
)

internal fun buildDownloadFileNameTemplatePreview(template: String?, resources: Resources): String {
    return renderManagedDownloadBaseName(
        title = resources.getString(AppR.string.settings_download_file_name_sample_title),
        artist = resources.getString(AppR.string.settings_download_file_name_sample_artist),
        album = resources.getString(AppR.string.settings_download_file_name_sample_album),
        source = resources.getString(AppR.string.settings_download_file_name_sample_source),
        songId = "123456",
        audioId = "456789",
        subAudioId = "789012",
        template = normalizeDownloadFileNameTemplate(template)
            ?: DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    )
}

internal fun insertDownloadFileNamePlaceholder(
    value: TextFieldValue,
    placeholder: String
): TextFieldValue {
    val textLength = value.text.length
    val start = value.selection.start.coerceIn(0, textLength)
    val end = value.selection.end.coerceIn(0, textLength)
    val rangeStart = minOf(start, end)
    val rangeEnd = maxOf(start, end)
    val updatedText = buildString(textLength - (rangeEnd - rangeStart) + placeholder.length) {
        append(value.text, 0, rangeStart)
        append(placeholder)
        append(value.text, rangeEnd, textLength)
    }
    return TextFieldValue(
        text = updatedText,
        selection = TextRange(rangeStart + placeholder.length)
    )
}

@Composable
internal fun DownloadFileNameSetting(savedTemplate: String?, onTemplateChange: (String?) -> Unit) {
    val template = savedTemplate ?: DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    var editing by remember { mutableStateOf(false) }
    AutoSettingsListItem(
        setting = AutoSettingsMetadata.requireSetting(AutoSettingsKeys.DOWNLOAD_FILE_NAME_TEMPLATE),
        leadingContent = {
            SettingIcon(
                key = AutoSettingsKeys.DOWNLOAD_FILE_NAME_TEMPLATE.name,
                painter = rememberVectorPainter(Icons.AutoMirrored.Outlined.TextSnippet),
                contentDescription = null
            )
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(template)
                Text(
                    text = stringResource(
                        CoreCommonR.string.settings_download_file_name_format_preview,
                        buildDownloadFileNameTemplatePreview(template, LocalResources.current)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        },
        trailingContent = { SettingChevron() },
        onClick = { editing = true }
    )
    if (editing) {
        DownloadFileNameDialog(
            savedTemplate = template,
            onDismiss = { editing = false },
            onApply = { value ->
                onTemplateChange(value)
                editing = false
            }
        )
    }
}

@Composable
private fun DownloadFileNameDialog(
    savedTemplate: String,
    onDismiss: () -> Unit,
    onApply: (String?) -> Unit
) {
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(savedTemplate)) }
    val effective = normalizeDownloadFileNameTemplate(draft.text) ?: DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
    val preview = buildDownloadFileNameTemplatePreview(effective, LocalResources.current)
    MiuixSettingsDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(CoreCommonR.string.settings_download_file_name_format)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                MiuixSettingsTextField(
                    value = draft,
                    onValueChange = { value ->
                        draft = value.copy(
                            text = value.text.replace('\r', ' ').replace('\n', ' ')
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(stringResource(CoreCommonR.string.settings_download_file_name_format_template))
                    },
                    minLines = 2,
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    placeholder = {
                        Text(DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE)
                    }
                )
                Text(
                    text = stringResource(CoreCommonR.string.settings_download_file_name_format_insert_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DOWNLOAD_FILE_NAME_PLACEHOLDERS.forEach { placeholder ->
                        AssistChip(
                            modifier = Modifier.heightIn(min = 40.dp),
                            onClick = {
                                draft =
                                    insertDownloadFileNamePlaceholder(
                                        value = draft,
                                        placeholder = placeholder
                                    )
                            },
                            label = {
                                Text(
                                    placeholder,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace
                                )
                            },
                            shape = CircleShape,
                            border = null,
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                labelColor = MaterialTheme.colorScheme.onSurface
                            )
                        )
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(CoreCommonR.string.settings_download_file_name_format_preview_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = preview,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        },
        confirmButton = {
            MiuixSettingsTextButton(
                onClick = {
                    onApply(
                        normalizeDownloadFileNameTemplate(draft.text)
                    )
                },
                enabled = effective != savedTemplate
            ) {
                Text(stringResource(CoreCommonR.string.action_apply))
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(
                onClick = {
                    draft = TextFieldValue(
                        DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
                    )
                    onApply(null)
                },
                enabled = savedTemplate != DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE ||
                    draft.text != DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
            ) {
                Text(stringResource(CoreCommonR.string.action_reset))
            }
        }
    )
}
