import NeriCore
import SwiftUI

/// 连接走哪里：代理、加密解析
struct NetworkPage: View {
    @Environment(AppModel.self) private var app
    @State private var editsProxy = false
    @State private var editsResolver = false

    var body: some View {
        @Bindable var settings = app.settings
        let route = settings.network.route
        Form {
            Section {
                Button { editsProxy = true } label: {
                    LabeledContent { Group { if let route { Text(verbatim: route.uri) } else { Text("已关闭") } }.foregroundStyle(.tint) } label: { Text("自定义代理").foregroundStyle(Color.primary) }
                }
            } footer: { Text("找歌和播放都走这个代理，换了马上生效；下载要重新打开应用后才换过来。不支持要密码的代理。") }
            Section {
                Toggle("绕过系统代理", isOn: route == nil ? $settings.network.bypassesSystemProxy : .constant(false)).disabled(route != nil)
            } footer: { Text(route == nil ? "不走系统设置里的 HTTP 代理，重新打开应用后生效。" : "正在使用自定义代理") }
            Section {
                Button { editsResolver = true } label: {
                    LabeledContent { Group { if let dns = settings.network.dns { Text(verbatim: dns.title) } else { Text("系统 DNS") } }.foregroundStyle(.tint) } label: { Text("加密 DNS").foregroundStyle(Color.primary) }
                }
            } footer: { Text("加密查询网址，不容易被劫持。用代理时由代理来查。局域网里的设备请填 IP 地址或 .local 结尾的名字。") }
            Section {
                NavigationLink { DataServerPage().pageBackdrop() } label: {
                    LabeledContent("局域网 MCP") { Text(app.dataServer.address == nil ? "已关闭" : "已开启") }
                }
            } footer: { Text("让电脑上的 AI 工具查你的听歌统计") }
        }
        .navigationTitle("网络")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: settings.network) { NetworkRoute.apply(settings.network) }
        .sheet(isPresented: $editsProxy) { ProxyEditor(uri: $settings.network.proxy) }
        .sheet(isPresented: $editsResolver) { ResolverEditor(url: $settings.network.resolver) }
    }
}

/// 填好并且格式正确才能存
private struct ProxyEditor: View {
    private enum Kind: Hashable { case off, http, socks }

    @Binding var uri: String
    @State private var kind: Kind
    @State private var host: String
    @State private var port: String
    @Environment(\.dismiss) private var dismiss

    init(uri: Binding<String>) {
        _uri = uri
        let saved = NetworkRoute.rules.savedProxy(uri: uri.wrappedValue)
        _kind = State(initialValue: saved.map { $0.isSocks ? .socks : .http } ?? .off)
        _host = State(initialValue: saved?.host ?? "")
        _port = State(initialValue: saved.map { String($0.port) } ?? "8080")
    }

    private var route: SyncProxyRoute? { NetworkRoute.rules.proxy(isSocks: kind == .socks, host: host, port: port) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("类型", selection: $kind) {
                        Text("不使用").tag(Kind.off)
                        Text(verbatim: "HTTP").tag(Kind.http)
                        Text(verbatim: "SOCKS5").tag(Kind.socks)
                    }
                    .pickerStyle(.segmented)
                }
                if kind != .off {
                    Section {
                        TextField("主机名或 IP 地址", text: $host).textContentType(.URL).keyboardType(.URL)
                        TextField("端口（1–65535）", text: $port).keyboardType(.numberPad)
                    } footer: { if route == nil { Text("填好地址和端口才能保存，地址里不要带 http://") } }
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                }
            }
            .animation(Motion.gentle, value: kind)
            .navigationTitle("自定义代理")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        uri = kind == .off ? "" : route?.uri ?? uri
                        dismiss()
                    }
                    .disabled(kind != .off && route == nil)
                }
            }
        }
        .presentationDetents([.medium])
    }
}

private struct ResolverEditor: View {
    private static let custom = "custom"

    @Binding var url: String
    @State private var choice: String
    @State private var address: String
    @Environment(\.dismiss) private var dismiss

    init(url: Binding<String>) {
        _url = url
        let saved = url.wrappedValue
        let isPreset = NetworkRoute.rules.providers.contains { $0.url == saved }
        _choice = State(initialValue: isPreset || saved.isEmpty ? saved : Self.custom)
        _address = State(initialValue: isPreset ? "" : saved)
    }

    private var resolver: SyncEncryptedDns? { NetworkRoute.rules.resolver(url: address) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("提供商", selection: $choice) {
                        Text("系统 DNS").tag("")
                        ForEach(NetworkRoute.rules.providers, id: \.url) { Text(verbatim: $0.title).tag($0.url) }
                        Text("自定义提供商").tag(Self.custom)
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }
                if choice == Self.custom {
                    Section { TextField("HTTPS 解析服务地址", text: $address).textContentType(.URL).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled() } footer: { if resolver == nil { Text("地址要以 https:// 开头，填对才能保存") } }
                }
            }
            .animation(Motion.gentle, value: choice)
            .navigationTitle("加密 DNS")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        url = choice == Self.custom ? resolver?.url ?? url : choice
                        dismiss()
                    }
                    .disabled(choice == Self.custom && resolver == nil)
                }
            }
        }
    }
}
