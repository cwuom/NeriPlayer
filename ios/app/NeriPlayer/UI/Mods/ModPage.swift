import NeriCore
import SwiftUI

/// 一个模组的全部：开关、它自己的设置、账号、权限和日志
struct ModPage: View {
    let id: String
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var fields: [ModField] = []
    /// 填了还没存的文字。离开输入框才会存，点按钮时要先替它存好
    @State private var drafts: [String: String] = [:]
    /// 正在写的那一轮
    @State private var saving: Task<Void, any Error>?
    @State private var isAdding = false
    @State private var signsIn = false
    @State private var confirmsRemoval = false
    @State private var sound: ModEffectStatus?

    var body: some View {
        if let mod = app.mods.info(id) {
            Form {
                identity(mod)
                if !mod.pages.isEmpty { pages(mod) }
                if mod.isScriptHost { scripts(mod) }
                if !fields.isEmpty { settings(mod) }
                if let login = mod.login { account(mod, login) }
                ModSyncSection(mod: mod)
                if let port = app.mods.ports[id] { ModPortSection(id: id, port: port) }
                if let sound, sound.reason != "none" { ModSoundSection(status: sound) }
                rights(mod, mod.rights.filter(\.isRisky), title: "需要留意")
                rights(mod, mod.rights.filter { !$0.isRisky }, title: "一般权限")
                if !mod.muted.isEmpty { muted(mod) }
                if mod.rights.isEmpty { Section("权限") { Text("这个模组不需要任何权限").foregroundStyle(.secondary) } }
                actions(mod)
            }
            .navigationTitle(Text(verbatim: mod.name))
            .navigationBarTitleDisplayMode(.inline)
            .task(id: mod) { await loadFields() }
            .task { await watchSound() }
            // 在询问里打开了选项，开关要跟着变
            .onChange(of: app.mods.agreedRevision) { Task { await loadFields() } }
            .modifier(ModInstalling(isAdding: $isAdding))
            .sheet(isPresented: $signsIn) { ModSignInSheet(mod: mod) }
        } else {
            ContentUnavailableView("这个模组已经卸载", systemImage: "puzzlepiece.extension")
        }
    }

    private func loadFields() async { if let latest = try? await app.mods.core.fields(id: id), latest != fields { fields = latest } }

    /// 播放侧的状态没有通知，页面开着的时候隔一会儿问一次
    private func watchSound() async {
        while !Task.isCancelled {
            let latest = app.mods.core.effects.status(id: id)
            if latest != sound { sound = latest }
            try? await Task.sleep(for: .seconds(1))
        }
    }

    private func identity(_ mod: ModInfo) -> some View {
        Section {
            ModIdentity(mod: mod)
            Toggle("启用", isOn: .init(get: { mod.isOn }, set: { app.mods.setOn(mod, $0) }))
        } footer: {
            VStack(alignment: .leading, spacing: 8) {
                if !mod.summary.isEmpty { Text(verbatim: mod.summary) }
                if let reason = mod.haltReason {
                    Label("这个模组多次出错，已自动停用：\(reason)", systemImage: "exclamationmark.triangle").foregroundStyle(.red)
                }
            }
        }
    }

    // MARK: 它的页面

    private func pages(_ mod: ModInfo) -> some View {
        Section("页面") {
            ForEach(mod.pages, id: \.link.id) { page in
                NavigationLink(value: Route.modPage(page.link)) {
                    Label {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(verbatim: page.title)
                            if !page.detail.isEmpty { Text(verbatim: page.detail).font(.footnote).foregroundStyle(.secondary) }
                        }
                    } icon: {
                        if let art = ModArt(page.shapes) { ModGlyph(art: art, size: 24) } else { Image(systemName: "rectangle.on.rectangle") }
                    }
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
            Button("导入脚本", systemImage: "plus") { isAdding = true }.disabled(app.mods.isBusy)
        } header: { Text("音源脚本") } footer: {
            if scripts.isEmpty { Text("导入洛雪音乐的自定义源脚本后，放不了的歌会交给它们播放。应用不附带任何脚本") }
        }
        Section {
            Toggle("优先使用洛雪音源", isOn: .init(get: { mod.asksScriptsFirst }, set: { app.mods.core.setAsksScriptsFirst(id: mod.id, isOn: $0) }))
        } footer: { Text("打开后先用导入的脚本播放，关闭时只在歌放不了的时候用") }
    }

    // MARK: 设置

    private func settings(_ mod: ModInfo) -> some View {
        Section("模组设置") {
            ForEach(fields, id: \.key) { field in
                ModFieldRow(field: field, draft: drafts[field.key]) { text in
                    drafts[field.key] = text
                    app.perform { try await keepDrafts() }
                } onSwitch: { isOn in
                    save { try await app.mods.core.setSwitch(id: id, key: field.key, isOn: isOn) }
                } onNumber: { number in
                    save { try await app.mods.core.setNumber(id: id, key: field.key, value: number) }
                } onDraft: { text in
                    drafts[field.key] = text
                } onPress: { press(field) }
                // 没在运行时设置照样能改，打开以后生效；按钮点了却没有人处理
                .disabled(field.kind == .button && !mod.isRunning)
            }
        }
    }

    private func press(_ field: ModField) {
        app.perform {
            try await keepDrafts()
            app.mods.core.press(id: id, key: field.key)
        }
    }

    /// 离开输入框和点按钮会一起叫到这里，排着队写，同一份不会写两遍。等的那一轮没写成也照样试自己的
    private func keepDrafts() async throws {
        while let saving { _ = await saving.result }
        guard !drafts.isEmpty else { return }
        let work = Task {
            defer { saving = nil }
            try await writeDrafts()
        }
        saving = work
        try await work.value
    }

    /// 存好了才划掉。没存成的下次点按钮时再存，不然按钮用的还是旧的
    private func writeDrafts() async throws {
        for key in drafts.keys {
            // 等前面几条写完的工夫可能又改了，照这一刻的写，免得旧的排在新的后面
            guard let text = drafts[key] else { continue }
            try await app.mods.core.setText(id: id, key: key, value: text)
            if drafts[key] == text { drafts[key] = nil }
        }
        await loadFields()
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

    /// 选过“不再提示”的几项，想改主意时从这里恢复
    private func muted(_ mod: ModInfo) -> some View {
        Section {
            ForEach(mod.muted, id: \.key) { wish in
                let right = wish.right.flatMap(ModRightText.init(rawValue:))
                HStack(spacing: 12) {
                    Image(systemName: right?.symbol ?? "switch.2").foregroundStyle(.secondary).frame(width: 26)
                    VStack(alignment: .leading, spacing: 3) {
                        if let right { Text(right.title) } else { Text(verbatim: wish.title) }
                        if right == nil { Text("模组的选项").font(.footnote).foregroundStyle(.secondary) }
                    }
                    Spacer(minLength: 0)
                    Button("恢复询问") { app.mods.core.askAgain(id: mod.id, wish: wish) }.buttonStyle(.borderless).oneLine()
                }
            }
        } header: { Text("不再提示") } footer: { Text("这些都关着，模组用到时也不会再弹窗问你") }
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
            NavigationLink { ModActivityPage(mod: mod).pageBackdrop() } label: {
                Label {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("执行轨迹")
                        Text("它做过什么、连接过哪些网站、改过什么").font(.footnote).foregroundStyle(.secondary)
                    }
                } icon: { Image(systemName: "point.topleft.down.to.point.bottomright.curvepath") }
            }
            NavigationLink { ModCodePage(mod: mod).pageBackdrop() } label: {
                Label {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(mod.fileCount > 0 ? "文件" : "源码")
                        if mod.fileCount > 0 { Text(verbatim: modFilesSummary(count: Int(mod.fileCount), bytes: mod.sizeBytes)).font(.footnote).foregroundStyle(.secondary) }
                    }
                } icon: { Image(systemName: mod.fileCount > 0 ? "folder" : "chevron.left.forwardslash.chevron.right") }
            }
            NavigationLink { ModLogPage(id: mod.id).pageBackdrop() } label: { Label("日志", systemImage: "list.bullet.rectangle") }
            if mod.isBundled, mod.isEdited { Button("恢复原版", systemImage: "arrow.uturn.backward") { app.mods.restore(mod) } }
            if !mod.isBundled {
                Button(mod.isScript ? "移除脚本" : "卸载", systemImage: "trash", role: .destructive) { confirmsRemoval = true }
                    .labelStyle(.destructive)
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

/// 模组对声音的处理有没有在起作用
private struct ModSoundSection: View {
    let status: ModEffectStatus

    var body: some View {
        Section {
            HStack(spacing: 12) {
                Image(systemName: "waveform.path").foregroundStyle(status.reason == nil ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary)).frame(width: 26)
                VStack(alignment: .leading, spacing: 3) {
                    Text("声音处理")
                    words.font(.footnote).foregroundStyle(.secondary)
                }
            }
            .accessibilityElement(children: .combine)
        }
    }

    private var words: Text {
        switch status.reason {
        case nil: Text("正在处理，占用一个处理器核心的 \(Double(status.cpuPercent).formatted(.number.precision(.fractionLength(1))))%")
        case "permission": Text("没有“处理声音”的权限，现在是原来的声音")
        case "full": Text("几个模组加起来太多，这个模组的没有放进去")
        case "idle", "starting": Text("播放音乐时起作用")
        case "format": Text("处理不了这首歌的音频格式")
        case "overload": Text("太占处理器，已经停下。减少环节以后会再试")
        default: Text("这台设备上用不了")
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
                .disabled(lines.isEmpty)
                Button("清空", systemImage: "trash") { app.mods.core.clearLogs(id: id) }.disabled(lines.isEmpty)
            }
        }
        .toolbar(lines.isEmpty ? .hidden : .automatic, for: .bottomBar)
    }
}
