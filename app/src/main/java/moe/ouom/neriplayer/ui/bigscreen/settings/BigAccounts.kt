package moe.ouom.neriplayer.ui.bigscreen.settings

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.activity.auth.BiliQrLoginActivity
import moe.ouom.neriplayer.activity.auth.NeteaseQrLoginActivity
import moe.ouom.neriplayer.activity.auth.YouTubeWebLoginActivity
import moe.ouom.neriplayer.activity.auth.loginIntent
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthState
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthState
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.tab.settings.auth.parseCookieMap
import moe.ouom.neriplayer.ui.viewmodel.auth.BiliAuthEvent
import moe.ouom.neriplayer.ui.viewmodel.auth.BiliAuthViewModel
import moe.ouom.neriplayer.ui.viewmodel.auth.YouTubeAuthEvent
import moe.ouom.neriplayer.ui.viewmodel.auth.YouTubeAuthViewModel
import moe.ouom.neriplayer.ui.viewmodel.debug.NeteaseAuthEvent
import moe.ouom.neriplayer.ui.viewmodel.debug.NeteaseAuthViewModel
import moe.ouom.neriplayer.util.platform.tryLaunch

/** 用手机扫码登录；已登录的再按一次可以退出 */
@Composable
internal fun BigAccountRows() {
    BigNeteaseAccountRow()
    BigBiliAccountRow()
    val youTubeEnabled by AppContainer.settingsRepo.youtubeEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    if (youTubeEnabled) BigYouTubeAccountRow()
    BigMusicServerRows()
}

@Composable
private fun BigNeteaseAccountRow() {
    val vm: NeteaseAuthViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.refreshAuthHealth() }
    val messages = LocalBigScreen.current::tellText
    LaunchedEffect(vm) { vm.events.collect { if (it is NeteaseAuthEvent.ShowSnack) messages(it.message) } }
    val signIn = rememberBigSignIn(NeteaseQrLoginActivity::class.java, NeteaseQrLoginActivity.RESULT_COOKIE) { vm.importCookiesFromMap(parseCookieMap(it)) }
    BigAccountRow(AppR.string.platform_netease, "netease", ui.health.state == SavedCookieAuthState.Valid, signIn, vm::clearCookies)
}

@Composable
private fun BigBiliAccountRow() {
    val vm: BiliAuthViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.refreshAuthHealth() }
    val messages = LocalBigScreen.current::tellText
    LaunchedEffect(vm) { vm.events.collect { if (it is BiliAuthEvent.ShowSnack) messages(it.message) } }
    val signIn = rememberBigSignIn(BiliQrLoginActivity::class.java, BiliQrLoginActivity.RESULT_COOKIE) { vm.importCookiesFromMap(vm.parseJsonToMap(it)) }
    BigAccountRow(AppR.string.platform_bilibili, "bilibili", ui.health.state == SavedCookieAuthState.Valid, signIn, vm::clearCookies)
}

@Composable
private fun BigYouTubeAccountRow() {
    val vm: YouTubeAuthViewModel = viewModel()
    val ui by vm.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.refreshAuthHealth() }
    val messages = LocalBigScreen.current::tellText
    LaunchedEffect(vm) { vm.events.collect { if (it is YouTubeAuthEvent.ShowSnack) messages(it.message) } }
    val signIn = rememberBigSignIn(YouTubeWebLoginActivity::class.java, YouTubeWebLoginActivity.RESULT_AUTH_JSON) { vm.importAuthFromJson(it) }
    BigAccountRow(CoreCommonR.string.library_tab_youtube_music, "youtube", ui.health.state == YouTubeAuthState.Valid, signIn, vm::clearAuth)
}

private fun BigEnvironment.tellText(text: UiText) = tell(text.resolve(context.resources))

@Composable
private fun rememberBigSignIn(page: Class<out Activity>, resultKey: String, onResult: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val latest by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        NPLogger.i("TvAccounts", "Sign-in page closed: page=${page.simpleName}, resultCode=${result.resultCode}")
        if (result.resultCode == Activity.RESULT_OK) latest(result.data?.getStringExtra(resultKey) ?: "{}")
    }
    return {
        AppContainer.pauseYouTubeBackgroundWebWorkForForegroundLogin()
        launcher.tryLaunch(loginIntent(context, page))
    }
}

@Composable
private fun BigAccountRow(@StringRes titleRes: Int, key: String, signedIn: Boolean, signIn: () -> Unit, signOut: () -> Unit) {
    val screen = LocalBigScreen.current
    val title = stringResource(titleRes)
    BigOptionRow(
        title = title,
        value = stringResource(if (signedIn) AppR.string.tv_signed_in else AppR.string.tv_sign_in_scan),
        icon = Icons.Rounded.AccountCircle,
        focusKey = "account/$key",
        onClick = {
            if (!signedIn) return@BigOptionRow signIn()
            screen.panels.show(title) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BigOptionRow(stringResource(CoreCommonR.string.settings_account_sign_in_again), icon = Icons.Rounded.QrCode2, onClick = {
                        screen.panels.close()
                        signIn()
                    })
                    BigOptionRow(stringResource(CoreCommonR.string.settings_saved_cookie_logout), icon = Icons.AutoMirrored.Rounded.Logout, onClick = {
                        screen.panels.close()
                        signOut()
                    })
                }
            }
        }
    )
}
