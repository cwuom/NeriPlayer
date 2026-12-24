package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModConsentAsk
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.manifest.ModPermissionRisk
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.feedback.LocalSnackbarRoom
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ask.modNameLine
import moe.ouom.neriplayer.ui.screen.mod.snack.ModSnackbarCurtain
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsButton
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialogContent
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.page.MiuixSettingsSectionIntro

/** 弹窗可能正好出现在用户要点的地方，头一小会儿不收“同意”和“不再提示” */
private const val READY_AFTER_MILLIS = 500L

/**
 * 模组用到关着的权限或选项时的询问。样子和说明都是应用的，模组写的话单独放在一个框里
 *
 * 模组弹的窗口总写着来自哪个模组，这里写的是应用自己在问，模组的提示条也不会出现在它上面
 */
@Composable
internal fun ModConsentDialog(ask: ModConsentAsk) = OriginalAppText {
    var ready by remember(ask) { mutableStateOf(false) }
    LaunchedEffect(ask) {
        delay(READY_AFTER_MILLIS)
        ready = true
    }
    ModSnackbarCurtain()
    CompositionLocalProvider(LocalSnackbarRoom provides null) { ModConsentBox(ask, ready) }
}

@Composable
private fun ModConsentBox(ask: ModConsentAsk, ready: Boolean) {
    val question = ask.question
    MiuixSettingsDialog(
        onDismissRequest = { ask.reply(ModConsentAnswer.Deny) },
        title = {
            val title = if (question.wish is ModWish.Permission) CoreCommonR.string.mod_consent_title else CoreCommonR.string.mod_consent_title_option
            Text(stringResource(title, modNameLine(question.mod.manifest.name)))
        },
        text = { ModConsentBody(question) },
        confirmButton = {
            MiuixSettingsButton(onClick = { ask.reply(ModConsentAnswer.Allow) }, enabled = ready) {
                Text(stringResource(CoreCommonR.string.mod_consent_agree))
            }
        },
        dismissButton = {
            MiuixSettingsTextButton(onClick = { ask.reply(ModConsentAnswer.Deny) }) {
                Text(stringResource(CoreCommonR.string.mod_consent_refuse))
            }
        },
        neutralButton = if (!question.canMute) null else {
            {
                MiuixSettingsTextButton(onClick = { ask.reply(ModConsentAnswer.Never) }, enabled = ready) {
                    Text(stringResource(CoreCommonR.string.mod_consent_never))
                }
            }
        }
    )
}

@Composable
private fun ModConsentBody(question: ModConsent) = MiuixSettingsDialogContent {
    ModConsentSeal()
    when (val wish = question.wish) {
        is ModWish.Permission -> ModConsentPermission(question.mod, wish)
        is ModWish.Option -> ModWords(
            stringResource(CoreCommonR.string.mod_consent_option),
            listOf(wish.setting.title, wish.setting.description).filter(String::isNotBlank).joinToString("\n")
        )
    }
    if (question.reason.isNotBlank()) ModWords(stringResource(CoreCommonR.string.mod_consent_reason), question.reason)
    Text(
        stringResource(if (question.canMute) CoreCommonR.string.mod_consent_never_note else CoreCommonR.string.mod_consent_later),
        style = MaterialTheme.typography.bodySmall
    )
}

/** 只有应用自己的询问里有这一行 */
@Composable
private fun ModConsentSeal() = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    val ink = MaterialTheme.colorScheme.primary
    Icon(Icons.Outlined.VerifiedUser, contentDescription = null, Modifier.size(18.dp), tint = ink)
    Text(stringResource(CoreCommonR.string.mod_consent_by_app), color = ink, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun ModConsentPermission(mod: InstalledMod, wish: ModWish.Permission) {
    val permission = wish.permission
    val hosts = mod.manifest.networkHosts + mod.serverHosts
    val risky = modPermissionRisk(mod.manifest, permission) == ModPermissionRisk.High
    val text = modPermissionText(permission, hosts)
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ModIconTile(modPermissionIcon(permission), warning = risky)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(text.title), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
            if (risky) ModTag(stringResource(CoreCommonR.string.mod_permissions_risky), warning = true)
            Text(stringResource(text.description), style = MaterialTheme.typography.bodyMedium)
            ModPermissionTags(permission, hosts, isNew = false)
        }
    }
}

/** 模组自己写的文字，一定写明是谁说的 */
@Composable
private fun ModWords(label: String, words: String) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
        .padding(horizontal = 14.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp)
) {
    Text(label, style = MaterialTheme.typography.labelMedium)
    Text(words, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
}

/** 详情页里列出选了“不再提示”的项目，可以恢复询问 */
@Composable
internal fun ModMutedRows(mod: InstalledMod, onAskAgain: (ModWish) -> Unit) {
    val muted = remember(mod.manifest, mod.muted) { mod.muted.mapNotNull { ModWish.find(mod.manifest, it) } }
    if (muted.isEmpty()) return
    MiuixSettingsSectionIntro(stringResource(CoreCommonR.string.mod_consent_never), stringResource(CoreCommonR.string.mod_muted_note))
    muted.forEach { wish ->
        val permission = (wish as? ModWish.Permission)?.permission
        ModRow(
            title = if (wish is ModWish.Option) wish.setting.title else permission?.let { stringResource(modPermissionText(it).title) }.orEmpty(),
            description = if (permission == null) stringResource(CoreCommonR.string.mod_muted_option) else "",
            leading = { ModIconTile(permission?.let(::modPermissionIcon) ?: Icons.Outlined.Tune) }
        ) {
            MiuixSettingsTextButton(onClick = { onAskAgain(wish) }) { Text(stringResource(CoreCommonR.string.mod_muted_restore)) }
        }
    }
}
