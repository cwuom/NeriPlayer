import NeriCore
import SwiftUI

/// 模组开放的端口：开没开、谁能访问、从哪里打开
struct ModPortSection: View {
    let id: String
    let port: ModPort
    @Environment(AppModel.self) private var app
    @Environment(\.scenePhase) private var phase
    @State private var address: ModPortAddress?
    @State private var isRead = false
    /// 换过密钥，或者离开应用时换了网络，地址都要重新取
    @State private var visits = 0
    @State private var showsCode = false
    @State private var asksToRenew = false

    private struct Reading: Equatable { var port: ModPort; var visits: Int }

    var body: some View {
        Section {
            Label {
                VStack(alignment: .leading, spacing: 3) {
                    Text("端口 \(String(port.number))").font(.body.weight(.medium))
                    Text(status).font(.footnote).foregroundStyle(port.problem == nil ? AnyShapeStyle(.secondary) : AnyShapeStyle(.orange))
                }
            } icon: { Image(systemName: "server.rack") }
            .accessibilityElement(children: .combine)
            if port.problem == "in-use" || port.problem == "failed" {
                Button("再试一次", systemImage: "arrow.clockwise") { app.perform { try await app.mods.core.ports.retry() } }
            }
            if port.isOpen {
                row("在这台设备上打开", address?.local)
                if port.isOnLan { lan }
                if port.needsKey { renewal }
            }
        } header: { Text("开放端口") } footer: {
            VStack(alignment: .leading, spacing: 8) {
                if port.isOpen, !port.needsKey { note("这个端口不需要密钥，能连上的人都可以用它。不放心的话就关掉“开放端口”") }
                if port.isOpen, port.wantsLan, !port.isOnLan { note("模组还想让同一网络里的设备访问，允许“让局域网访问端口”以后才会开给它们") }
                if port.isOpen { Text("应用在后台又没有放歌时，系统会暂停它，端口要等你回到应用才接着开。") }
            }
        }
        .task(id: Reading(port: port, visits: visits)) {
            address = try? await app.mods.core.ports.address(id: id)
            isRead = true
        }
        .onChange(of: phase) { if phase == .active { visits += 1 } }
    }

    private var status: LocalizedStringResource {
        switch port.problem {
        case "invalid": "没有开成，端口要在 1024 到 65535 之间"
        case "reserved": "没有开成，这个端口是应用自己要用的"
        case "in-use": "没有开成，这个端口被其他程序占着"
        case .some: "没有开成，原因写在日志里"
        case nil:
            if !port.isOpen { "没有开放。打开模组并允许“开放端口”以后才会开" }
            else if port.isOnLan { "已开放，同一网络里的设备也能访问" }
            else { "已开放，只有这台设备能访问" }
        }
    }

    private func note(_ text: LocalizedStringKey) -> some View { Label(text, systemImage: "exclamationmark.triangle").foregroundStyle(.orange) }

    /// 屏幕可能正在被截图，显示的地址不带密钥，复制和扫码得到的才带
    private func row(_ title: LocalizedStringKey, _ address: String?) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                if let address {
                    Text(verbatim: address.components(separatedBy: "?")[0]).font(.footnote.monospaced()).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.8)
                } else if isRead {
                    Text("现在没有连上 Wi-Fi 或热点").font(.footnote).foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
            if let address {
                Button("复制", systemImage: "doc.on.doc") {
                    if port.needsKey { copySecret(address, app: app, told: "已复制，地址里带着密钥，不要发给不信任的人") } else { copyText(address, app: app) }
                }
                .labelStyle(.iconOnly)
                .buttonStyle(.bordered)
                .buttonBorderShape(.circle)
            }
        }
    }

    @ViewBuilder
    private var lan: some View {
        row("在其他设备上打开", address?.lan)
        if let address = address?.lan {
            Button(showsCode ? "收起二维码" : "显示二维码", systemImage: "qrcode") { withAnimation(Motion.gentle) { showsCode.toggle() } }
            if showsCode, let code = QrPicture.draw(address) {
                Image(uiImage: code).interpolation(.none).resizable().scaledToFit().frame(width: 200)
                    .clipShape(.rect(cornerRadius: 14, style: .continuous))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                    .accessibilityLabel("二维码")
                    .transition(.opacity.combined(with: .scale(scale: 0.96)))
            }
        }
    }

    private var renewal: some View {
        Button("更换密钥", systemImage: "key") { asksToRenew = true }
            .confirmationDialog("更换密钥？", isPresented: $asksToRenew, titleVisibility: .visible) {
                Button("更换密钥", role: .destructive) {
                    app.perform {
                        try await app.mods.core.ports.renewKey(id: id)
                        visits += 1
                        app.show("密钥已更换", symbol: "key")
                    }
                }
            } message: { Text("旧地址马上失效，正在连着的也会断开") }
    }
}
