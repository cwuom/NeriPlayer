package moe.ouom.neriplayer.ui.tv.settings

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
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.ui.tv.component.TvForm
import moe.ouom.neriplayer.ui.tv.component.TvFormField
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.ui.viewmodel.server.MusicServerViewModel

private const val TAG = "TvMusicServers"
private const val Label = "label"
private const val Address = "address"
private const val User = "user"
private const val Password = "password"

/** 自己的音乐服务器：已有的点开可以移除，下面一行添加新的 */
@Composable
internal fun TvMusicServerRows() {
    val tv = LocalTv.current
    val accounts = AppContainer.subsonicAccounts
    val servers by accounts.profiles.collectAsStateWithLifecycle()
    LaunchedEffect(accounts) { loadServers() }
    val remove = stringResource(CoreCommonR.string.server_remove)
    servers.forEach { server ->
        val name = server.displayLabel
        TvOptionRow(title = name, summary = server.baseUrl, icon = Icons.Rounded.Dns, focusKey = "server/${server.id}", onClick = {
            tv.panels.show(name) {
                TvConfirm(stringResource(CoreCommonR.string.server_remove_warning, name), remove, tv.panels, Icons.Rounded.Delete) {
                    tv.scope.launch { accounts.remove(server.id) }
                }
            }
        })
    }
    val add = stringResource(CoreCommonR.string.server_add)
    TvOptionRow(
        title = add, summary = "Subsonic · Navidrome", icon = Icons.Rounded.Add, focusKey = "server_add",
        onClick = { tv.panels.show(add) { TvMusicServerForm() } }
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

@Composable
private fun ColumnScope.TvMusicServerForm() {
    val tv = LocalTv.current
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
                tv.panels.close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                NPLogger.w(TAG, "Adding a music server failed: ${failure.javaClass.simpleName}")
                error = MusicServerViewModel.userError(failure, accountInput = true)
            } finally {
                busy = false
            }
        }
    }
    TvForm(
        fields = remember {
            listOf(
                TvFormField(Address, CoreCommonR.string.server_address, type = KeyboardType.Uri, hint = "https://music.example.com"),
                TvFormField(User, CoreCommonR.string.server_username, type = KeyboardType.Email),
                TvFormField(Password, CoreCommonR.string.server_password, type = KeyboardType.Password),
                TvFormField(Label, CoreCommonR.string.server_label, required = false)
            )
        },
        submitLabel = stringResource(CoreCommonR.string.server_connect),
        busy = busy,
        message = error?.let { stringResource(it) },
        onSubmit = ::connect
    )
}
