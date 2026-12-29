import NeriCore
import SwiftUI

/// 一起听的名字、默认规则、服务器和身份
struct TogetherSettingsPage: View {
    /// 从设置里进来时多一个打开面板的入口
    var opensPanel = false
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var address = ""
    @State private var result: (text: LocalizedStringResource, isGood: Bool)?
    @State private var isChecking = false
    @State private var confirmsReset = false
    @AppStorage("together.group") private var group = TogetherGroup.cloud
    @State private var lanName = ""

    var body: some View {
        let together = app.together
        Form {
            if opensPanel {
                Section {
                    Button { router.showsTogether = true } label: {
                        LabeledContent {
                            if app.lan.isActive { Text("同一 Wi-Fi · \(app.lan.state.people.count) 台") } else { Text(together.room.map { "\($0.members.count) 人在听" } ?? "未入房") }
                        } label: { Label("打开一起听", systemImage: "person.2") }
                    }
                } footer: { Text("和朋友同步听同一首歌，也能从播放页的菜单里打开") }
            }
            Section { TogetherGroupPicker(group: $group) }.listSectionSpacing(14)
            if group == .lan {
                Section("昵称") { LanNameField(name: $lanName) }.disabled(app.lan.isActive)
                if !app.lan.isActive || app.lan.state.isHost { LanRulesSection(rules: app.lan.state.rules) }
                Section { LanNudgeRow(nudgeMs: Int(app.lan.state.nudgeMs)) } footer: { Text("蓝牙音箱和功放常有自己的延迟，听起来不齐时在这里补") }
            } else if let profile = together.profile {
                Section("朋友看到的名字") { NicknameField(saved: profile.nickname) }.disabled(together.isActive)
                if !together.isActive { RulesSection(rules: profile.rules, isEditable: true) }
                server(profile)
                Section {
                    Button("重置身份", role: .destructive) { confirmsReset = true }
                        .confirmationDialog("重置身份？", isPresented: $confirmsReset, titleVisibility: .visible) {
                            Button("重置", role: .destructive) {
                                app.perform {
                                    try await together.resetIdentity()
                                    app.show("身份已重置")
                                }
                            }
                        } message: { Text("旧的身份会失效，朋友会把你当成新来的人") }
                } footer: { Text(together.isActive ? "离开房间后才能修改名字、服务器和身份" : "进房间时用来认出你是谁，只存在这台设备上") }
                .disabled(together.isActive)
            }
        }
        .animation(Motion.gentle, value: group)
        .navigationTitle("一起听")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            await together.loadProfile()
            if let profile = together.profile, !profile.usesDefaultServer { address = profile.server }
        }
    }

    private func server(_ profile: TogetherProfile) -> some View {
        Section {
            TextField("留空使用内置服务器", text: $address)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .onChange(of: address) { result = nil }
            HStack {
                Button("测试一下") { test() }.disabled(isChecking)
                Spacer()
                if isChecking { ProgressView() }
                Button("保存") { save() }.fontWeight(.semibold).disabled(address.trimmed == (profile.usesDefaultServer ? "" : profile.server))
            }
            .buttonStyle(.borderless)
            if let result {
                Label { Text(result.text) } icon: { Image(systemName: result.isGood ? "checkmark.circle" : "exclamationmark.triangle") }
                    .font(.subheadline)
                    .foregroundStyle(result.isGood ? .green : .red)
            }
        } header: { Text("一起听服务器") } footer: {
            if address.trimmed.lowercased().hasPrefix("http://") {
                Label("HTTP 连接不加密，房间凭据和播放状态可能被他人读取。建议使用 HTTPS。", systemImage: "lock.open").foregroundStyle(.orange)
            } else {
                Text("可以换成自己搭的服务器，分享邀请时会带上它的地址")
            }
        }
        .disabled(app.together.isActive)
    }

    private func test() {
        let asked = address
        isChecking = true
        Task {
            let problem = await app.together.check(server: asked)
            isChecking = false
            // 等的时候又改了地址，这个结果说的不是它
            guard asked == address else { return }
            withAnimation(Motion.snappy) { result = problem.map { ($0, false) } ?? ("服务器可以用", true) }
        }
    }

    private func save() {
        let asked = address
        Task {
            if let problem = await app.together.use(server: asked) {
                guard asked == address else { return }
                withAnimation(Motion.snappy) { result = (problem, false) }
            } else {
                app.show("一起听服务器设置已保存")
            }
        }
    }
}
