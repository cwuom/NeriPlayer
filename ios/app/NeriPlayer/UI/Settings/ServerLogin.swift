import NeriCore
import SwiftUI

struct ServerLoginView: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var isConnecting = false
    @State private var failure: ErrorKind?
    @State private var form = OpenForm()

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("地址，例如 https://music.example.com", text: $address).keyboardType(.URL).textContentType(.URL)
                    TextField("用户名", text: $username).textContentType(.username)
                    SecureField("密码", text: $password).textContentType(.password)
                } footer: {
                    if address.lowercased().hasPrefix("http://") {
                        Label("这个地址没有加密，同一网络里的人可能看到你听的内容。能用 https 时尽量用 https。", systemImage: "lock.open").foregroundStyle(.orange)
                    }
                }
                Section { TextField("显示名称（可不填）", text: $name) }
                if let failure { Label(String(localized: failure.text), systemImage: failure.symbol).foregroundStyle(.red) }
            }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .navigationTitle("添加音乐服务器")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") {
                        form.close()
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isConnecting { ProgressView() } else { Button("连接", action: connect).disabled(address.isEmpty || username.isEmpty) }
                }
            }
        }
        .interactiveDismissDisabled(isConnecting || !(address + username + password + name).isEmpty)
    }

    private func connect() {
        isConnecting = true
        failure = nil
        Task {
            defer { isConnecting = false }
            do {
                let server = try await app.core.addServer(name: name, address: address, username: username, password: password, form: form)
                app.show("已连接 \(server.name)")
                dismiss()
            } catch { if !error.isCancellation { failure = error.kind } }
        }
    }
}

extension ServerInfo: @retroactive Identifiable {}

/// 改服务器的名字，或者换了密码后重新登录
struct ServerEditView: View {
    let server: ServerInfo
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var password = ""
    @State private var isSaving = false
    @State private var confirmsRemoval = false
    @State private var failure: ErrorKind?
    @State private var form = OpenForm()

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledContent("地址", value: server.address)
                    LabeledContent("用户名", value: server.username)
                    LabeledContent("显示名称") { TextField(server.address, text: $name).multilineTextAlignment(.trailing) }
                    SecureField("新密码", text: $password).textContentType(.password)
                } footer: { Text("密码留空就不变。要换地址或用户名，请另外添加一个服务器，已经收藏的歌不会自动跟过去。") }
                if let failure { Label(String(localized: failure.text), systemImage: failure.symbol).foregroundStyle(.red) }
                ServerLikesSection()
                Section { Button("移除服务器", role: .destructive) { confirmsRemoval = true } }
                    .confirmationDialog("移除“\(server.name)”？", isPresented: $confirmsRemoval, titleVisibility: .visible) {
                        Button("移除", role: .destructive) {
                            app.perform { try await app.core.removeServer(id: server.id) }
                            dismiss()
                        }
                    } message: { Text("在线歌曲不能再播放，已下载的会留着，服务器上的音乐不受影响。") }
            }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .navigationTitle("编辑服务器")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") {
                        form.close()
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) { if isSaving { ProgressView() } else { Button("保存", action: save) } }
            }
        }
        .interactiveDismissDisabled(isSaving || !password.isEmpty)
        .onAppear { name = server.name }
    }

    private func save() {
        isSaving = true
        failure = nil
        Task {
            defer { isSaving = false }
            do {
                try await app.core.updateServer(id: server.id, name: name, password: password, form: form)
                dismiss()
            } catch { if !error.isCancellation { failure = error.kind } }
        }
    }
}
