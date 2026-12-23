package moe.ouom.neriplayer.ui.screen.tab.settings.auth

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.settings.LocalSettingsHighlight

/** [more] 默认收起，点“更多平台”才显示 */
internal data class RegionalAccountGroups(
    val primary: List<SettingsAccountCardUiState>,
    val more: List<SettingsAccountCardUiState>
)

/** 海外用户先看到 YouTube 和已经登录的平台，网易云、B 站收进“更多平台”；国内保持原来的顺序 */
internal fun List<SettingsAccountCardUiState>.groupedForRegion(international: Boolean): RegionalAccountGroups {
    if (!international) return RegionalAccountGroups(primary = this, more = emptyList())
    val (primary, more) = sortedByDescending { it.platform == SettingsAccountPlatform.YouTube }
        .partition { it.platform == SettingsAccountPlatform.YouTube || it.hasSavedAuthorization }
    return RegionalAccountGroups(primary, more)
}

internal val SettingsAccountPlatform.loginSearchTarget: String?
    get() = when (this) {
        SettingsAccountPlatform.Netease -> "manual:netease_login"
        SettingsAccountPlatform.Bilibili -> "manual:bili_login"
        SettingsAccountPlatform.YouTube -> "manual:youtube_login"
        SettingsAccountPlatform.QqMusic -> null
    }

@Composable
internal fun RegionalAccountCards(
    accounts: List<SettingsAccountCardUiState>,
    international: Boolean,
    onLogin: (SettingsAccountPlatform) -> Unit,
    onManageSaved: (SettingsAccountPlatform) -> Unit,
    modifier: Modifier = Modifier,
    suppressInactiveNavigationSurface: Boolean = false,
    fallbackColor: Color? = null
) {
    val groups = accounts.groupedForRegion(international)
    val searchTarget = LocalSettingsHighlight.current.targetId
    // 从设置搜索跳过来时要找的卡片可能收着，先展开
    val searched = groups.more.any { it.platform.loginSearchTarget == searchTarget }
    var expanded by rememberSaveable { mutableStateOf(searched) }
    LaunchedEffect(searched) { if (searched) expanded = true }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsAccountCardsContent(
            accounts = groups.primary,
            onLogin = onLogin,
            onManageSaved = onManageSaved,
            suppressInactiveNavigationSurface = suppressInactiveNavigationSurface,
            fallbackColor = fallbackColor
        )
        if (groups.more.isEmpty()) return@Column
        HapticTextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.align(Alignment.CenterHorizontally).testTag("settingsAccountMorePlatforms")
        ) {
            Text(stringResource(CoreCommonR.string.settings_account_more_platforms))
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
        }
        AnimatedVisibility(visible = expanded) {
            SettingsAccountCardsContent(
                accounts = groups.more,
                onLogin = onLogin,
                onManageSaved = onManageSaved,
                modifier = Modifier.testTag("settingsAccountMoreCards"),
                suppressInactiveNavigationSurface = suppressInactiveNavigationSurface,
                fallbackColor = fallbackColor
            )
        }
    }
}
