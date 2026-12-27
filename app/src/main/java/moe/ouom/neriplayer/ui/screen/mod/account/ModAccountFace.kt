package moe.ouom.neriplayer.ui.screen.mod.account

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.mod.account.ModAccountCard
import moe.ouom.neriplayer.mod.source.ModSync
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.ui.screen.mod.ModIconTile
import moe.ouom.neriplayer.ui.screen.mod.ModRow
import moe.ouom.neriplayer.ui.screen.mod.ModTag
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch
import moe.ouom.neriplayer.util.format.formatDate

/** 音源写了图标的和内置平台的账号卡片画得一样，没写的用名字的第一个字 */
@Composable
internal fun ModSourceFace(mod: InstalledMod, size: Dp) {
    val source = mod.contributions.source
    val icon = rememberModIcon(source?.icon) ?: return ModAvatar(mod.id, source?.name.orEmpty(), size)
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.32f)).background(colors.secondaryContainer), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, Modifier.size(size * 0.57f), tint = colors.onSecondaryContainer)
    }
}

/** 登录着时是账号的头像，[fallback] 垫在下面，没有头像或者没加载出来时就看到它 */
@Composable
internal fun ModAccountAvatar(mod: InstalledMod, fallback: @Composable () -> Unit) {
    val url = mod.accountCard.avatarUrl.takeIf { mod.accountName != null } ?: return fallback()
    Box(Modifier.clip(CircleShape)) {
        fallback()
        AsyncImage(
            url, stringResource(CoreCommonR.string.settings_account_avatar, mod.contributions.source?.name.orEmpty()),
            Modifier.matchParentSize(), contentScale = ContentScale.Crop
        )
    }
}

/** 名字下面的说明和标记，内容都由模组给出。标记过了期就不再显示 */
@Composable
internal fun ModAccountFacts(card: ModAccountCard) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    card.detail?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val badge = remember(card) { card.shownBadge(System.currentTimeMillis()) } ?: return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        ModTag(badge)
        card.expiresAt?.let {
            Text(
                stringResource(CoreCommonR.string.mod_account_until, formatDate(it)), style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1
            )
        }
    }
}

internal fun modSyncs(mod: InstalledMod): List<ModSync> = ModSync.entries.filter { it.offeredBy(mod) }

internal class ModSyncLook(@StringRes val title: Int, @StringRes val about: Int, val icon: ImageVector) {
    companion object {
        fun of(sync: ModSync) = when (sync) {
            ModSync.Likes -> ModSyncLook(CoreCommonR.string.mod_sync_likes, CoreCommonR.string.mod_sync_likes_about, Icons.Outlined.FavoriteBorder)
            ModSync.Plays -> ModSyncLook(CoreCommonR.string.mod_sync_plays, CoreCommonR.string.mod_sync_plays_about, Icons.Outlined.History)
        }
    }
}

/** 要不要把收藏和听过的歌告诉平台。默认都关着，平台不支持或者没登录时不出现。[slot] 是图标占的地方，和上面一行的头像一样宽时文字才对得齐 */
@Composable
internal fun ModSyncRows(
    mod: InstalledMod, slot: Modifier = Modifier, onChange: (ModSync, Boolean) -> Unit = { sync, on -> AppContainer.mods.manager.setSynced(mod.id, sync, on) }
) = modSyncs(mod).forEach { sync ->
    val on = sync.chosenIn(mod)
    val look = ModSyncLook.of(sync)
    ModRow(
        stringResource(look.title), Modifier.toggleable(on, role = Role.Switch) { onChange(sync, it) },
        description = stringResource(look.about), leading = { Box(slot, Alignment.Center) { ModIconTile(look.icon) } }
    ) { MiuixSettingsSwitch(checked = on, onCheckedChange = null) }
}
