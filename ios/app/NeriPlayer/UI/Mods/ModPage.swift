import NeriCore
import SwiftUI

/// 一个模组的全部：开关、它自己的设置、账号、权限和日志
struct ModPage: View {
    let id: String
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var fields: [ModField] = []
    @State private var isAdding = false
    @State private var signsIn = false
    @State private var confirmsRemoval = false

    var body: some View {
        if let mod = app.mods.info(id) {
            Form {
                identity(mod)
                if mod.isScriptHost { scripts(mod) }
                if !fields.isEmpty { settings(mod) }
                if let login = mod.login { account(mod, login) }
                if let port = app.mods.ports[id] { ModPortSection(id: id, port: port) }
                rights(mod, mod.rights.filter(\.isRisky), title: "需要留意")
                rights(mod, mod.rights.filter { !$0.isRisky }, title: "一般权限")
                if mod.rights.isEmpty { Section("权限") { Text("这个模组不需要任何权限").foregroundStyle(.secondary) } }
                actions(mod)
            }
            .navigationTitle(Text(verbatim: mod.name))
            .navigationBarTitleDisplayMode(.inline)
            .task(id: mod) { await loadFields() }
            .modifier(ModInstalling(isAdding: $isAdding))
            .sheet(isPresented: $signsIn) { ModSignInSheet(mod: mod) }
        } else {
            ContentUnavailableView("这个模组已经卸载", systemImage: "puzzlepiece.extension")
        }
    }

    private func loadFields() async { if let latest = try? await app.mods.core.fields(id: id), latest != fields { fields = latest } }

    private func identity(_ mod: ModInfo) -> some View {
        Section {
            ModIdentity(mod: mod)
            Toggle("启用", isOn: .init(get: { mod.isOn }, set: { app.mods.setOn(mod, $0) }))
        } footer: {
            VStack(alignment: .leading, spacing: 8) {
                if !mod.summary.isEmpty { Text(verbatim: mod.summary) }
                if let reason = mod.haltReason {
                    Label("这个模组多次超时或占用过多内存，已自动停用：\(reason)", systemImage: "exclamationmark.triangle").foregroundStyle(.red)
                }
            }
        }
    }

    // MARK: 洛雪音源

    @ViewBuilder
    private func scripts(_ mod: ModInfo) -> some View {
        let scripts = app.mods.scripts
        Section {
            ForEach(scripts, id: \.id) { ModRow(mod: $0) }
            Button("导入脚本", systemImage: "plus") { isAdding = true }
        } header: { Text("音源脚本") } footer: {
            if scripts.isEmpty { Text("导入洛雪音乐的自定义源脚本后，网易云放不了的歌会交给它们播放。应用不附带任何脚本") }
        }
        Section {
            Toggle("优先使用洛雪音源", isOn: .init(get: { mod.asksScriptsFirst }, set: { app.mods.core.setAsksScriptsFirst(id: mod.id, isOn: $0) }))
        } footer: { Text("打开后网易云的歌先用导入的脚本播放，关闭时只在原平台放不了的时候用") }
    }

    // MARK: 设置

    private func settings(_ mod: ModInfo) -> some View {
        Section("模组设置") {
            ForEach(fields, id: \.key) { field in
                ModFieldRow(field: field) { text in
                    save { try await app.mods.core.setText(id: id, key: field.key, value: text) }
                } onSwitch: { isOn in
                    save { try await app.mods.core.setSwitch(id: id, key: field.key, isOn: isOn) }
                } onNumber: { number in
                    save { try await app.mods.core.setNumber(id: id, key: field.key, value: number) }
                } onPress: {
                    app.mods.core.press(id: id, key: field.key)
                }
                // 没在运行时设置照样能改，打开以后生效；按钮点了却没有人处理
                .disabled(field.kind == .button && !mod.isRunning)
            }
        }
    }

    private func save(_ work: @escaping () async throws -> Void) {
        app.perform {
            try await work()
            await loadFields()
        }
    }

    // MARK: 账号

    private func account(_ mod: ModInfo, _ login: ModLogin) -> some View {
        let isAllowed = mod.rights.contains { $0.id == ModRightText.account.rawValue && $0.isGranted }
        return Section {
            if let name = login.accountName {
                LabeledContent {
                    Button(login.isExpired ? "重新登录" : "退出登录") {
                        if login.isExpired { signsIn = true } else { app.perform { try await app.mods.core.logins.signOut(id: mod.id) } }
                    }
                } label: {
                    Text(login.isExpired ? "登录已过期：\(name)" : "已登录：\(name)").foregroundStyle(login.isExpired ? AnyShapeStyle(.orange) : AnyShapeStyle(.primary))
                }
            } else {
                Button("登录\(login.sourceName)") { signsIn = true }.disabled(!isAllowed || !mod.isRunning)
            }
        } header: { Text("账号") } footer: {
            if !isAllowed { Text("需要先允许“登录账号”权限") }
        }
    }

    // MARK: 权限

    @ViewBuilder
    private func rights(_ mod: ModInfo, _ rights: [ModRight], title: LocalizedStringKey) -> some View {
        if !rights.isEmpty {
            Section(title) {
                ModRightRows(rights: rights, hosts: mod.hosts) { right in
                    .init(get: { right.isGranted }, set: { app.mods.setGranted(mod, right.id, $0) })
                }
            }
        }
    }

    // MARK: 其他

    private func actions(_ mod: ModInfo) -> some View {
        Section {
            if let notice = mod.updateNotice {
                VStack(alignment: .leading, spacing: 4) {
                    Label("作者发布了新版本", systemImage: "sparkles")
                    Text(verbatim: notice).font(.footnote).foregroundStyle(.secondary)
                    // 地址来自脚本，只有点了才去读，要不要装仍由用户在确认页决定
                    if let link = mod.updateLink { Button("更新") { app.mods.read(link: link) }.font(.subheadline.weight(.semibold)) }
                }
            }
            if mod.canCheckUpdate { Button("检查更新", systemImage: "arrow.triangle.2.circlepath") { app.mods.checkUpdate(mod) }.disabled(app.mods.isBusy) }
            if let page = URL(string: mod.homepage), page.scheme == "https" || page.scheme == "http" { Link(destination: page) { Label("主页", systemImage: "house") } }
            NavigationLink { ModSourcePage(id: mod.id, name: mod.name).pageBackdrop() } label: { Label("源码", systemImage: "chevron.left.forwardslash.chevron.right") }
            NavigationLink { ModLogPage(id: mod.id).pageBackdrop() } label: { Label("日志", systemImage: "list.bullet.rectangle") }
            if mod.isBundled, mod.isEdited { Button("恢复原版", systemImage: "arrow.uturn.backward") { app.mods.restore(mod) } }
            if !mod.isBundled {
                Button(mod.isScript ? "移除脚本" : "卸载", systemImage: "trash", role: .destructive) { confirmsRemoval = true }
                    .confirmationDialog(Text("卸载「\(mod.name)」？"), isPresented: $confirmsRemoval, titleVisibility: .visible) {
                        Button(mod.isScript ? "移除脚本" : "卸载", role: .destructive) {
                            app.mods.uninstall(mod)
                            dismiss()
                        }
                    } message: { Text("模组保存的数据、设置和登录状态会一起删除，无法恢复。歌单里来自它的歌曲会保留，但不能再播放") }
            }
        }
    }
}

/// 模组自己的运行记录和报错，新的在前
struct ModLogPage: View {
    let id: String
    @Environment(AppModel.self) private var app

    var body: some View {
        // 读一下计数，有新日志时跟着刷新
        let _ = app.mods.logRevision
        let lines = app.mods.core.logs(id: id)
        List(lines, id: \.id) { line in
            VStack(alignment: .leading, spacing: 3) {
                Text(Date(timeIntervalSince1970: Double(line.timeMs) / 1000), format: .dateTime.hour().minute().second()).font(.caption2).foregroundStyle(.secondary)
                Text(verbatim: line.message).font(.footnote.monospaced()).foregroundStyle(line.isError ? AnyShapeStyle(.red) : AnyShapeStyle(.primary)).textSelection(.enabled)
            }
        }
        .listStyle(.plain)
        .overlay { if lines.isEmpty { ContentUnavailableView("还没有日志", systemImage: "list.bullet.rectangle") } }
        .navigationTitle("日志")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button("复制", systemImage: "doc.on.doc") {
                    copyText(lines.map { "\(Date(timeIntervalSince1970: Double($0.timeMs) / 1000).ISO8601Format()) \($0.message)" }.joined(separator: "\n"), app: app)
                }
                Button("清空", systemImage: "trash") { app.mods.core.clearLogs(id: id) }
            }
        }
        .toolbar(lines.isEmpty ? .hidden : .automatic, for: .bottomBar)
    }
}

struct ModSourcePage: View {
    let id: String
    let name: String
    @Environment(AppModel.self) private var app
    @State private var source: String?

    var body: some View {
        ScrollView([.vertical, .horizontal]) {
            if let source {
                Text(verbatim: source).font(.footnote.monospaced()).textSelection(.enabled).padding(16).frame(maxWidth: .infinity, alignment: .leading)
            } else {
                ProgressView().padding(40)
            }
        }
        .defaultScrollAnchor(.topLeading)
        .navigationTitle("源码")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { if let source { ShareLink(item: source, preview: SharePreview(Text(verbatim: name))) } }
        .task {
            do { source = try await app.mods.core.source(id: id) } catch { app.report(error) }
        }
    }
}
