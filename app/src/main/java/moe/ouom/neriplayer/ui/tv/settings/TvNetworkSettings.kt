package moe.ouom.neriplayer.ui.tv.settings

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
import moe.ouom.neriplayer.ui.tv.component.TvForm
import moe.ouom.neriplayer.ui.tv.component.TvFormField
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.shell.LocalTv
import moe.ouom.neriplayer.ui.tv.shell.TvEnvironment

private const val DefaultProxyPort = "8080"
private const val Host = "host"
private const val Port = "port"
private const val Address = "address"
private const val CustomDns = "custom"

@Composable
internal fun TvNetworkRows() {
    val repo = AppContainer.settingsRepo
    val schema = AutoSettingsSchema.network
    val stored by remember(repo) { repo.settingFlow(schema.proxyEndpoint) }.collectAsStateWithLifecycle(initialValue = "")
    val proxy = NetworkProxyEndpoint.parse(stored)
    TvProxyRow(proxy)
    // 设了自定义代理时，绕过系统代理不起作用
    if (proxy == null) TvEntrySwitch(schema.bypassProxy, repo.bypassProxyFlow, repo::setBypassProxy)
    TvDnsRow()
}

@Composable
private fun TvProxyRow(current: NetworkProxyEndpoint?) {
    val tv = LocalTv.current
    val title = stringResource(CoreCommonR.string.settings_custom_proxy)
    val options = listOf(
        TvChoice(Proxy.Type.DIRECT, stringResource(CoreCommonR.string.network_proxy_off)),
        TvChoice(Proxy.Type.HTTP, "HTTP"),
        TvChoice(Proxy.Type.SOCKS, "SOCKS5")
    )
    TvOptionRow(
        title = title,
        summary = current?.uri ?: stringResource(CoreCommonR.string.network_proxy_disabled),
        value = options.first { it.value == (current?.type ?: Proxy.Type.DIRECT) }.label,
        focusKey = "proxy",
        onClick = {
            tv.panels.show(title) {
                TvChoiceList(options, current?.type ?: Proxy.Type.DIRECT) { type ->
                    if (type == Proxy.Type.DIRECT) tv.saveProxy("")
                    else tv.panels.show(title, options.first { it.value == type }.label) { TvProxyForm(type, current) }
                }
            }
        }
    )
}

private fun TvEnvironment.saveProxy(uri: String) {
    panels.close()
    scope.launch { AppContainer.settingsRepo.setSetting(AutoSettingsSchema.network.proxyEndpoint, uri) }
}

@Composable
private fun ColumnScope.TvProxyForm(type: Proxy.Type, current: NetworkProxyEndpoint?) {
    val tv = LocalTv.current
    var invalid by remember { mutableStateOf(false) }
    TvForm(
        fields = remember(current) {
            listOf(
                TvFormField(Host, CoreCommonR.string.network_proxy_host, current?.host.orEmpty(), KeyboardType.Uri),
                TvFormField(Port, CoreCommonR.string.network_proxy_port, current?.port?.toString() ?: DefaultProxyPort, KeyboardType.Number)
            )
        },
        submitLabel = stringResource(CoreCommonR.string.action_confirm),
        message = if (invalid) stringResource(AppR.string.tv_form_check) else null
    ) { values ->
        val endpoint = NetworkProxyEndpoint.fromFields(type, values.getValue(Host), values.getValue(Port).trim())
        invalid = endpoint == null
        if (endpoint != null) tv.saveProxy(endpoint.uri)
    }
}

@Composable
private fun TvDnsRow() {
    val tv = LocalTv.current
    val repo = AppContainer.settingsRepo
    val setting = AutoSettingsSchema.network.dohEndpoint
    val stored by remember(repo) { repo.settingFlow(setting) }.collectAsStateWithLifecycle(initialValue = "")
    val title = stringResource(CoreCommonR.string.settings_dns_over_https)
    val options = listOf(TvChoice("", stringResource(CoreCommonR.string.network_system_dns))) +
        DnsProvider.entries.map { TvChoice(it.url, it.title) } +
        TvChoice(CustomDns, stringResource(CoreCommonR.string.network_custom_dns))
    val known = options.firstOrNull { it.value == stored }
    fun save(address: String) {
        tv.panels.close()
        tv.scope.launch { repo.setSetting(setting, address) }
    }
    TvOptionRow(
        title = title,
        summary = stringResource(CoreCommonR.string.settings_dns_over_https_desc),
        value = known?.label ?: parseDohEndpoint(stored)?.host,
        focusKey = "dns",
        onClick = {
            tv.panels.show(title) {
                TvChoiceList(options, known?.value ?: CustomDns) { chosen ->
                    if (chosen != CustomDns) save(chosen)
                    else tv.panels.show(title) { TvDnsForm(if (known == null) stored else "", onSave = ::save) }
                }
            }
        }
    )
}

@Composable
private fun ColumnScope.TvDnsForm(current: String, onSave: (String) -> Unit) {
    var invalid by remember { mutableStateOf(false) }
    TvForm(
        fields = remember(current) {
            listOf(TvFormField(Address, CoreCommonR.string.network_resolver_url, current, KeyboardType.Uri, hint = "https://dns.example/dns-query"))
        },
        submitLabel = stringResource(CoreCommonR.string.action_confirm),
        message = if (invalid) stringResource(AppR.string.tv_form_check) else null
    ) { values ->
        val endpoint = parseDohEndpoint(values.getValue(Address))
        invalid = endpoint == null
        if (endpoint != null) onSave(endpoint.toString())
    }
}
