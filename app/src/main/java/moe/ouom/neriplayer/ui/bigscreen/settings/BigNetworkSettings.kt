package moe.ouom.neriplayer.ui.bigscreen.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.net.Proxy
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.network.proxy.DnsProvider
import moe.ouom.neriplayer.network.proxy.NetworkProxyEndpoint
import moe.ouom.neriplayer.network.proxy.parseDohEndpoint
import moe.ouom.neriplayer.ui.bigscreen.component.BigForm
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormField
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen

private const val DefaultProxyPort = "8080"
private const val Host = "host"
private const val Port = "port"
private const val Address = "address"
private const val CustomDns = "custom"

@Composable
internal fun BigNetworkRows() {
    val repo = AppContainer.settingsRepo
    val schema = AutoSettingsSchema.network
    val stored by remember(repo) { repo.settingFlow(schema.proxyEndpoint) }.collectAsStateWithLifecycle(initialValue = "")
    val proxy = NetworkProxyEndpoint.parse(stored)
    BigProxyRow(proxy)
    // 设了自定义代理时，绕过系统代理不起作用
    if (proxy == null) BigEntrySwitch(schema.bypassProxy, repo.bypassProxyFlow, repo::setBypassProxy)
    BigDnsRow()
}

@Composable
private fun BigProxyRow(current: NetworkProxyEndpoint?) {
    val screen = LocalBigScreen.current
    val title = stringResource(CoreCommonR.string.settings_custom_proxy)
    val options = listOf(
        BigChoice(Proxy.Type.DIRECT, stringResource(CoreCommonR.string.network_proxy_off)),
        BigChoice(Proxy.Type.HTTP, "HTTP"),
        BigChoice(Proxy.Type.SOCKS, "SOCKS5")
    )
    BigOptionRow(
        title = title,
        summary = current?.uri ?: stringResource(CoreCommonR.string.network_proxy_disabled),
        value = options.first { it.value == (current?.type ?: Proxy.Type.DIRECT) }.label,
        focusKey = "proxy",
        onClick = {
            screen.panels.show(title) {
                BigChoiceList(options, current?.type ?: Proxy.Type.DIRECT) { type ->
                    if (type == Proxy.Type.DIRECT) screen.saveProxy("")
                    else screen.panels.show(title, options.first { it.value == type }.label) { BigProxyForm(type, current) }
                }
            }
        }
    )
}

private fun BigEnvironment.saveProxy(uri: String) {
    panels.close()
    scope.launch { AppContainer.settingsRepo.setSetting(AutoSettingsSchema.network.proxyEndpoint, uri) }
}

@Composable
private fun ColumnScope.BigProxyForm(type: Proxy.Type, current: NetworkProxyEndpoint?) {
    val screen = LocalBigScreen.current
    var invalid by remember { mutableStateOf(false) }
    BigForm(
        fields = remember(current) {
            listOf(
                BigFormField(Host, CoreCommonR.string.network_proxy_host, current?.host.orEmpty(), KeyboardType.Uri),
                BigFormField(Port, CoreCommonR.string.network_proxy_port, current?.port?.toString() ?: DefaultProxyPort, KeyboardType.Number)
            )
        },
        submitLabel = stringResource(CoreCommonR.string.action_confirm),
        message = if (invalid) stringResource(AppR.string.tv_form_check) else null
    ) { values ->
        val endpoint = NetworkProxyEndpoint.fromFields(type, values.getValue(Host), values.getValue(Port).trim())
        invalid = endpoint == null
        if (endpoint != null) screen.saveProxy(endpoint.uri)
    }
}

@Composable
private fun BigDnsRow() {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val setting = AutoSettingsSchema.network.dohEndpoint
    val stored by remember(repo) { repo.settingFlow(setting) }.collectAsStateWithLifecycle(initialValue = "")
    val title = stringResource(CoreCommonR.string.settings_dns_over_https)
    val options = listOf(BigChoice("", stringResource(CoreCommonR.string.network_system_dns))) +
        DnsProvider.entries.map { BigChoice(it.url, it.title) } +
        BigChoice(CustomDns, stringResource(CoreCommonR.string.network_custom_dns))
    val known = options.firstOrNull { it.value == stored }
    fun save(address: String) {
        screen.panels.close()
        screen.scope.launch { repo.setSetting(setting, address) }
    }
    BigOptionRow(
        title = title,
        summary = stringResource(CoreCommonR.string.settings_dns_over_https_desc),
        value = known?.label ?: parseDohEndpoint(stored)?.host,
        focusKey = "dns",
        onClick = {
            screen.panels.show(title) {
                BigChoiceList(options, known?.value ?: CustomDns) { chosen ->
                    if (chosen != CustomDns) save(chosen)
                    else screen.panels.show(title) { BigDnsForm(if (known == null) stored else "", onSave = ::save) }
                }
            }
        }
    )
}

@Composable
private fun ColumnScope.BigDnsForm(current: String, onSave: (String) -> Unit) {
    var invalid by remember { mutableStateOf(false) }
    BigForm(
        fields = remember(current) {
            listOf(BigFormField(Address, CoreCommonR.string.network_resolver_url, current, KeyboardType.Uri, hint = "https://dns.example/dns-query"))
        },
        submitLabel = stringResource(CoreCommonR.string.action_confirm),
        message = if (invalid) stringResource(AppR.string.tv_form_check) else null
    ) { values ->
        val endpoint = parseDohEndpoint(values.getValue(Address))
        invalid = endpoint == null
        if (endpoint != null) onSave(endpoint.toString())
    }
}
