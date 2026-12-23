import NeriCore
import SwiftUI

/// 已经登录的账号：还有没有效、什么时候确认过，可以重新登录或退出
struct AccountSheet: View {
    let site: LoginSite
    let signInAgain: () -> Void
    @State private var asksSignOut = false
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let info = app.accounts[site]
        NavigationStack {
            Form {
                Section {
                    VStack(spacing: 10) {
                        CoverImage(reference: info?.avatarUrl, size: 76, cornerRadius: 38, symbol: "person")
                        Text(verbatim: info?.name ?? "").font(.title3.weight(.semibold))
                        if let info { AccountStatus(info: info) }
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                Section {
                    Button("重新登录") {
                        dismiss()
                        signInAgain()
                    }
                    Button("退出登录", role: .destructive) { asksSignOut = true }
                        .confirmationDialog("退出登录？", isPresented: $asksSignOut, titleVisibility: .visible) {
                            Button("退出\(String(localized: site.platform.displayName))", role: .destructive) {
                                app.perform { try await app.core.signOut(platform: site.platform) }
                                dismiss()
                            }
                        }
                } footer: { Text("登录信息只存在这台设备的钥匙串里。") }
            }
            .navigationTitle(site.platform.displayName)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

struct AccountStatus: View {
    let info: AccountInfo

    var body: some View {
        if info.isExpired {
            Label("登录已失效，请重新登录", systemImage: "exclamationmark.triangle.fill").font(.footnote).foregroundStyle(.orange)
        } else if info.savedAtMs > 0 {
            Text("最近更新于 \(Date(timeIntervalSince1970: Double(info.savedAtMs) / 1000).formatted(.relative(presentation: .named)))").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

extension AccountsState {
    subscript(site: LoginSite) -> AccountInfo? {
        switch site {
        case .netease: netease
        case .bilibili: bilibili
        case .youtube: youtube
        }
    }
}
