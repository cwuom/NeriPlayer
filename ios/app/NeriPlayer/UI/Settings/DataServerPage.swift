import NeriCore
import SwiftUI
import UniformTypeIdentifiers

/// 局域网 MCP：开关、地址和给 AI 工具用的提示词
struct DataServerPage: View {
    @Environment(AppModel.self) private var app
    @State private var port = ""
    @State private var showsOptions = false
    @State private var asksToReset = false

    private var validPort: Int? { Int(port).flatMap { (1024...65_535).contains($0) ? $0 : nil } }

    var body: some View {
        @Bindable var settings = app.settings
        let server = app.dataServer, usbOnly = settings.dataServer.usbOnly
        Form {
            Section {
                Button {
                    if server.address == nil { start() } else { server.stop() }
                } label: {
                    HStack {
                        Text(server.address == nil ? "开启服务" : "停止服务").foregroundStyle(server.address == nil ? AnyShapeStyle(.tint) : AnyShapeStyle(.red))
                        Spacer()
                        if server.isStarting { ProgressView() }
                    }
                }
                .disabled(server.isStarting || (server.address == nil && validPort == nil))
            } footer: {
                switch server.problem {
                case .offline: Text("无法连接局域网，请检查 Wi-Fi 或热点").foregroundStyle(.red)
                case .failed: Text("服务启动失败，请检查端口或更换端口后重试").foregroundStyle(.red)
                case nil: Text(server.address == nil ? "开启后，连着同一个 Wi-Fi 的电脑上，AI 工具就能查你的听歌统计，比如问它“我这周听了什么”。" : "切到后台又没有在放歌时会暂停，回到应用就恢复。退出应用后要重新开启。")
                }
            }
            if let address = server.address { connection(address) }
            Section {
                DisclosureGroup("更多选项", isExpanded: $showsOptions) {
                    Group {
                        LabeledContent("端口") {
                            TextField("端口", text: $port).keyboardType(.numberPad).multilineTextAlignment(.trailing).monospacedDigit()
                        }
                        Toggle("只接受 USB 连接", isOn: $settings.dataServer.usbOnly)
                    }
                    .disabled(server.address != nil || server.isStarting)
                }
            } footer: {
                if showsOptions {
                    if server.address != nil { Text("停止服务以后才能改") }
                    else if validPort == nil { Text("端口填 1024 到 65535 之间的数字").foregroundStyle(.red) }
                    else if usbOnly { Text("不对局域网开放，用数据线连接电脑，再用 iproxy 转发端口") }
                }
            }
        }
        .animation(Motion.gentle, value: server.address)
        .haptic(.success, trigger: server.address) { $1 != nil }
        .navigationTitle("局域网 MCP")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { port = String(settings.dataServer.port) }
    }

    @ViewBuilder private func connection(_ address: String) -> some View {
        Section {
            Button("复制提示词", systemImage: "text.bubble") {
                copy(String(localized: "请使用 Streamable HTTP 连接 NeriPlayer 的 MCP 服务。\n服务地址：\(address)\n请求头：Authorization: Bearer \(app.dataServer.token)\n请调用 get_listening_stats，按我指定的时段总结听歌情况。查近几天时请传正整数 days，例如近 14 天传 days=14，包含今天。回复时请勿显示访问令牌。"))
            }
            Button("复制客户端配置", systemImage: "curlybraces") { copy(app.core.listeningData.clientConfig(address: address, token: app.dataServer.token)) }
        } header: { Text("下一步：发给电脑上的 AI 工具") } footer: { Text("提示词可以直接发给 AI，配置用来填进支持 MCP 的软件。里面带着访问令牌，只发给自己的工具。") }
        Section("地址") {
            Text(verbatim: address).monospaced().textSelection(.enabled)
            // 只听本机地址时，电脑要先转发端口才连得上
            if app.settings.dataServer.usbOnly { Text(verbatim: "iproxy \(app.settings.dataServer.port) \(app.settings.dataServer.port)").font(.footnote.monospaced()).foregroundStyle(.secondary).textSelection(.enabled) }
            Button("重置令牌", systemImage: "arrow.trianglehead.2.clockwise") { asksToReset = true }
                .confirmationDialog("重置令牌？", isPresented: $asksToReset, titleVisibility: .visible) {
                    Button("重置令牌", role: .destructive) {
                        app.dataServer.resetToken()
                        app.show("访问令牌已重置")
                    }
                } message: { Text("已经连上的工具会断开，要重新复制一次提示词或配置给它们。") }
        }
    }

    private func start() {
        guard let validPort else { return }
        app.settings.dataServer.port = validPort
        Task { await app.dataServer.start(app.settings.dataServer) }
    }

    /// 带着令牌的文字十分钟后从剪贴板里消失
    private func copy(_ text: String) {
        UIPasteboard.general.setItems([[UTType.plainText.identifier: text]], options: [.expirationDate: Date.now.addingTimeInterval(600)])
        app.show("已复制")
    }
}
