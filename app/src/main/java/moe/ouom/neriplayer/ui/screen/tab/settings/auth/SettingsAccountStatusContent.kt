package moe.ouom.neriplayer.ui.screen.tab.settings.auth

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.ui.screen.mod.account.ModAccountCards
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthState
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAccount
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthState
import moe.ouom.neriplayer.ui.component.account.neteaseAccountTitle
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.youtube.config.YouTubeFeatureGate
import moe.ouom.neriplayer.ui.region.rememberIsInternational
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.screen.tab.settings.state.collectAsStateWithLifecycleCompat
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.state.formatSyncTime
import kotlin.coroutines.cancellation.CancellationException

private const val TAG = "SettingsAccounts"

internal fun accountStatusText(
    resources: Resources,
    valid: Boolean,
    hasSaved: Boolean,
    relativeTime: String,
    validRes: Int,
    savedInvalidRes: Int,
    missingRes: Int
): String {
    if (valid) return resources.getString(validRes, relativeTime)
    val statusRes = if (hasSaved) savedInvalidRes else missingRes
    return resources.getString(statusRes)
}

@Composable
private fun accountSavedAtText(savedAt: Long): String =
    if (savedAt > 0L) formatSyncTime(savedAt) else stringResource(CoreCommonR.string.time_just_now)

internal fun hasValidSavedCookieHealth(state: SavedCookieAuthState): Boolean =
    state == SavedCookieAuthState.Valid

internal fun hasValidYouTubeAuthHealth(state: YouTubeAuthState): Boolean =
    state == YouTubeAuthState.Valid

internal fun shouldLoadSettingsAccountProfiles(
    screenActive: Boolean,
    settingsVisible: Boolean,
    activePage: SettingsPage?
): Boolean = screenActive && settingsVisible && activePage == SettingsPage.Accounts

/** Recomposes its reader only when the answer changes, not on every change of [settingsVisible]. */
internal fun accountProfilesActiveState(
    screenActive: Boolean,
    settingsVisible: () -> Boolean,
    activePage: SettingsPage?
): State<Boolean> = derivedStateOf { shouldLoadSettingsAccountProfiles(screenActive, settingsVisible(), activePage) }

@Composable
internal fun SettingsLoginExpandedContent(
    controller: SettingsAccountAuthController,
    onOpenMusicServers: () -> Unit,
    isActive: Boolean = true
) {
    val biliVm = controller.biliVm
    val youtubeVm = controller.youtubeVm
    val neteaseVm = controller.neteaseVm
    val bili by biliVm.uiState.collectAsStateWithLifecycleCompat()
    val youtube by youtubeVm.uiState.collectAsStateWithLifecycleCompat()
    val netease by neteaseVm.uiState.collectAsStateWithLifecycleCompat()
    val biliAuthorizationFlow = remember {
        AppContainer.biliCookieRepo.cookieFlow.map { cookies ->
            SettingsAccountAuthorizationSnapshot(cookies)
        }.distinctUntilChanged()
    }
    val neteaseAuthorizationFlow = remember {
        AppContainer.neteaseCookieRepo.cookieFlow.map { cookies ->
            SettingsAccountAuthorizationSnapshot(cookies)
        }.distinctUntilChanged()
    }
    val youtubeAuthorizationFlow = remember {
        AppContainer.youtubeAuthRepo.authFlow.map { auth ->
            SettingsYouTubeAccountAuthorizationSnapshot(auth)
        }.distinctUntilChanged()
    }
    val emptyAuthorization = remember { SettingsAccountAuthorizationSnapshot(emptyMap()) }
    val emptyYouTubeAuthorization = remember { SettingsYouTubeAccountAuthorizationSnapshot(YouTubeAuthBundle()) }
    val biliAuthorization by biliAuthorizationFlow.collectAsStateWithLifecycle(initialValue = emptyAuthorization)
    val neteaseAuthorization by neteaseAuthorizationFlow.collectAsStateWithLifecycle(initialValue = emptyAuthorization)
    val youtubeAuthorization by youtubeAuthorizationFlow.collectAsStateWithLifecycle(initialValue = emptyYouTubeAuthorization)
    val youtubeEnabled by AppContainer.settingsRepo.youtubeEnabledFlow.collectAsStateWithLifecycle(
        initialValue = YouTubeFeatureGate.isEnabled()
    )
    val serverConfigured = rememberMusicServerConfigured(AppContainer.subsonicRepository.accounts)
    val biliProfile = rememberSettingsAccountProfile(
        request = SettingsAccountProfileRequest(bili.hasSavedCookies, bili.health.savedAt, biliAuthorization.identity),
        isActive = isActive
    ) { loadBiliAccountProfile(biliAuthorization) }
    val neteaseProfile = rememberSettingsAccountProfile(
        request = SettingsAccountProfileRequest(netease.hasSavedCookies, netease.health.savedAt, neteaseAuthorization.identity),
        isActive = isActive
    ) { loadNeteaseAccountProfile(neteaseAuthorization) }
    // 续期只改时间戳, 资料按账号会话身份读取, 不随 savedAt 重读
    val youtubeProfile = rememberSettingsAccountProfileLoad(
        request = SettingsAccountProfileRequest(youtube.hasSavedAuth, 0L, youtubeAuthorization.identity),
        isActive = isActive && youtubeEnabled
    ) { loadYouTubeAccountProfile(youtubeAuthorization) }

    LaunchedEffect(biliVm, youtubeVm, neteaseVm) {
        biliVm.refreshAuthHealth()
        neteaseVm.refreshAuthHealth()
        youtubeVm.refreshAuthHealth()
    }

    val international = rememberIsInternational()
    val neteaseAccounts by AppContainer.neteaseCookieRepo.accountsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val neteaseActiveAccountId by AppContainer.neteaseCookieRepo.activeAccountIdFlow.collectAsStateWithLifecycle(initialValue = null)
    var pendingRemoveAccount by remember { mutableStateOf<NeteaseAccount?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RegionalAccountCards(
            international = international,
            accounts = listOf(
                SettingsAccountCardUiState(
                    platform = SettingsAccountPlatform.Netease,
                    hasSavedAuthorization = netease.hasSavedCookies,
                    authorizationComplete = hasValidSavedCookieHealth(netease.health.state),
                    savedAtLabel = accountSavedAtText(netease.health.savedAt),
                    profile = neteaseProfile.profile,
                    profileLoading = neteaseProfile.loading
                ),
                SettingsAccountCardUiState(
                    platform = SettingsAccountPlatform.Bilibili,
                    hasSavedAuthorization = bili.hasSavedCookies,
                    authorizationComplete = hasValidSavedCookieHealth(bili.health.state),
                    savedAtLabel = accountSavedAtText(bili.health.savedAt),
                    profile = biliProfile.profile,
                    profileLoading = biliProfile.loading
                ),
                SettingsAccountCardUiState(
                    platform = SettingsAccountPlatform.YouTube,
                    hasSavedAuthorization = youtube.hasSavedAuth,
                    authorizationComplete = hasValidYouTubeAuthHealth(youtube.health.state),
                    savedAtLabel = accountSavedAtText(youtube.health.savedAt),
                    profile = youtubeProfile.profile,
                    profileLoading = youtubeProfile.loading,
                    profileSignedOut = youtubeProfile.signedOut
                )
            ),
            onLogin = controller.actions::openPlatformLogin,
            onManageSaved = controller.actions::openPlatformSavedAuthorization
        )
        if (neteaseAccounts.isNotEmpty()) {
            SettingsNeteaseAccountsSection(
                accounts = neteaseAccounts,
                activeAccountId = neteaseActiveAccountId,
                onAddAccount = controller::openNeteaseSheet,
                onSwitch = neteaseVm::switchAccount,
                onSetPrimary = neteaseVm::setPrimaryAccount,
                onRemove = { accountId ->
                    pendingRemoveAccount = neteaseAccounts.firstOrNull { it.accountId == accountId }
                }
            )
        }
        SettingsPlatformSyncCard(
            neteaseSignedIn = neteaseAuthorization.neteaseSignedIn,
            biliSignedIn = biliAuthorization.biliSignedIn,
            serverConfigured = serverConfigured,
            hideSignedOutPlatforms = international
        )
        SettingsMusicServerCard(onOpenMusicServers)
        ModAccountCards()
    }

    pendingRemoveAccount?.let { account ->
        MiuixSettingsDialog(
            onDismissRequest = { pendingRemoveAccount = null },
            title = { Text(stringResource(CoreCommonR.string.settings_netease_remove_confirm_title)) },
            text = {
                Text(stringResource(CoreCommonR.string.settings_netease_remove_confirm_message, neteaseAccountTitle(account)))
            },
            confirmButton = {
                MiuixSettingsTextButton(
                    onClick = {
                        neteaseVm.removeAccount(account.accountId)
                        pendingRemoveAccount = null
                    }
                ) {
                    Text(stringResource(CoreCommonR.string.action_delete))
                }
            },
            dismissButton = {
                MiuixSettingsTextButton(onClick = { pendingRemoveAccount = null }) {
                    Text(stringResource(CoreCommonR.string.action_cancel))
                }
            }
        )
    }
}

/**
 * 至少有一个启用的音乐服务器时才允许开启服务器播放记录同步。
 * 加密账号存储读不出来时按未配置处理，开关保持不可用，不能拖垮整页账号管理。
 */
@Composable
private fun rememberMusicServerConfigured(accounts: SubsonicAccounts): Boolean {
    val profiles by accounts.profiles.collectAsStateWithLifecycle()
    LaunchedEffect(accounts) {
        try {
            accounts.load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(TAG, "music server accounts unavailable", error)
        }
    }
    return remember(profiles) { profiles.any { it.enabled } }
}

internal class SettingsAccountEntryAction(
    private val hasSaved: Boolean,
    private val onOpenSaved: () -> Unit,
    private val onOpenSheet: () -> Unit
) {
    val onClick: () -> Unit = {
        if (hasSaved) onOpenSaved() else onOpenSheet()
    }
}
