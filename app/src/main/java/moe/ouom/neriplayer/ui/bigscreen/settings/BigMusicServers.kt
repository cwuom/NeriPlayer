package moe.ouom.neriplayer.ui.bigscreen.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.ui.bigscreen.component.BigForm
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormField
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.viewmodel.server.MusicServerViewModel

private const val TAG = "TvMusicServers"
private const val Label = "label"
private const val Address = "address"
private const val User = "user"
private const val Password = "password"

/** 自己的音乐服务器：已有的点开可以移除，下面一行添加新的 */
@Composable
internal fun BigMusicServerRows() {
    val screen = LocalBigScreen.current
    val accounts = AppContainer.subsonicAccounts
    val servers by accounts.profiles.collectAsStateWithLifecycle()
    LaunchedEffect(accounts) { loadServers() }
    val remove = stringResource(CoreCommonR.string.server_remove)
    servers.forEach { server ->
        val name = server.displayLabel
        BigOptionRow(title = name, summary = server.baseUrl, icon = Icons.Rounded.Dns, focusKey = "server/${server.id}", onClick = {
            screen.panels.show(name) {
                BigConfirm(stringResource(CoreCommonR.string.server_remove_warning, name), remove, screen.panels, Icons.Rounded.Delete) {
                    screen.scope.launch { screen.removeServer(server.id) }
                }
            }
        })
    }
    val add = stringResource(CoreCommonR.string.server_add)
    BigOptionRow(
        title = add, summary = "Subsonic · Navidrome", icon = Icons.Rounded.Add, focusKey = "server_add",
        onClick = { screen.panels.show(add) { BigMusicServerForm() } }
    )
}

private val SubsonicProfile.displayLabel: String get() = label.ifBlank { baseUrl }

private suspend fun loadServers() = try {
    AppContainer.subsonicAccounts.load()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    NPLogger.w(TAG, "Loading music servers failed", error)
}

/** 存储写满时删不掉，说一声，不能让应用崩掉 */
private suspend fun BigEnvironment.removeServer(id: String) {
    try {
        AppContainer.subsonicAccounts.remove(id)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w(TAG, "Removing a music server failed: profile=$id", error)
        tell(context.getString(CoreCommonR.string.server_error_remove_account))
    }
}

@Composable
private fun ColumnScope.BigMusicServerForm() {
    val screen = LocalBigScreen.current
    val scope = rememberStorageSafeScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    fun connect(values: Map<String, String>) {
        busy = true
        error = null
        scope.launch {
            try {
                AppContainer.subsonicRepository.addAccount(
                    values.getValue(Label), values.getValue(Address), values.getValue(User), values.getValue(Password)
                )
                screen.panels.close()
            } catch (failure: Exception) {
                // 连接超时也是一种取消，要告诉用户没连上；只有离开页面才接着往外抛
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                NPLogger.w(TAG, "Adding a music server failed: ${failure.javaClass.simpleName}")
                error = MusicServerViewModel.userError(failure, accountInput = true)
            } finally {
                busy = false
            }
        }
    }
    BigForm(
        fields = remember {
            listOf(
                BigFormField(Address, CoreCommonR.string.server_address, type = KeyboardType.Uri, hint = "https://music.example.com"),
                BigFormField(User, CoreCommonR.string.server_username, type = KeyboardType.Email),
                BigFormField(Password, CoreCommonR.string.server_password, type = KeyboardType.Password),
                BigFormField(Label, CoreCommonR.string.server_label, required = false)
            )
        },
        submitLabel = stringResource(CoreCommonR.string.server_connect),
        busy = busy,
        message = error?.let { stringResource(it) },
        onSubmit = ::connect
    )
}
