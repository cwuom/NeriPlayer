import NeriCore
import SwiftUI

/// 设置 → 模组。第一次来的人先看到它是什么、怎么添加，再往下是已有的
struct ModsPage: View {
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @State private var isAdding = false
    @State private var confirmsOff = false

    var body: some View {
        let mods = app.mods
        Form {
            Section {
                VStack(alignment: .leading, spacing: 14) {
                    Text("模组是装上就能用的小功能，随时可以关掉。").font(.subheadline).foregroundStyle(.secondary)
                    Button { isAdding = true } label: {
                        Label("添加模组", systemImage: "plus").fontWeight(.semibold).frame(maxWidth: .infinity).padding(.vertical, 4).foregroundStyle(onAccent)
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                    .disabled(mods.isBusy)
                }
                .padding(.vertical, 6)
            }
            if !mods.installed.isEmpty {
                Section("已安装") { ForEach(mods.installed, id: \.id) { ModRow(mod: $0) } }
            }
            Section {
                ForEach(mods.bundled, id: \.id) { ModRow(mod: $0) }
            } header: { Text("自带") } footer: { Text("不用下载，打开开关就能用。") }
            if mods.list.contains(where: \.isOn) {
                Section {
                    Button("停用全部模组", role: .destructive) { confirmsOff = true }
                        .confirmationDialog("停用全部模组？", isPresented: $confirmsOff, titleVisibility: .visible) {
                            Button("全部停用", role: .destructive) { mods.turnOffAll() }
                        }
                } footer: { Text("应用出现异常时，先全部停用再逐个打开。设置和数据会保留。") }
            }
        }
        .navigationTitle("模组")
        .navigationBarTitleDisplayMode(.inline)
        .modifier(ModInstalling(isAdding: $isAdding))
    }
}

/// 选好文件或链接以后弹出确认页。模组列表和“洛雪音源”两处共用
struct ModInstalling: ViewModifier {
    @Binding var isAdding: Bool
    @Environment(AppModel.self) private var app

    func body(content: Content) -> some View {
        @Bindable var mods = app.mods
        content
            .overlay { if mods.isBusy { ProgressView().controlSize(.large).padding(24).background(.regularMaterial, in: .rect(cornerRadius: 18, style: .continuous)) } }
            .sheet(isPresented: $isAdding) { ModAddSheet() }
            // 先把上一张面板收起来，确认页才弹得出来
            .sheet(item: .init(get: { isAdding ? nil : mods.candidate }, set: { mods.candidate = $0 })) { ModInstallSheet(candidate: $0) }
    }
}

extension ModCandidate: @retroactive Identifiable {
    public var id: ObjectIdentifier { ObjectIdentifier(self) }
}

/// 从文件还是从链接，两条路放在一起
private struct ModAddSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var picksFile = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Button { picksFile = true } label: { Label("选择模组文件", systemImage: "folder") }
                } header: { Text("从文件安装") } footer: { Text("作者发给你的 .js 或 .zip 文件，存进“文件”以后就能选。") }
                Section {
                    TextField(text: $link, prompt: Text(verbatim: "https://")) { Text("链接") }
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .onSubmit(load)
                    PasteButton(payloadType: String.self) { items in
                        guard let first = items.first else { return }
                        Task { @MainActor in link = first.trimmed }
                    }
                    .labelStyle(.titleAndIcon)
                    .buttonBorderShape(.capsule)
                    Button("加载", action: load).disabled(link.trimmed.isEmpty)
                } header: { Text("从链接安装") } footer: { Text("填写模组文件的 https 链接。加载后会先显示它需要的权限，不会直接运行") }
            }
            .navigationTitle("添加模组")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
            // 不同来源给出的类型五花八门，这里不按类型过滤，内容由解析器核对
            .fileImporter(isPresented: $picksFile, allowedContentTypes: [.javaScript, .zip, .plainText, .data]) { result in
                switch result {
                case .success(let url):
                    dismiss()
                    app.mods.read(file: url)
                case .failure(let error): app.report(error)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func load() {
        guard !link.trimmed.isEmpty else { return }
        dismiss()
        app.mods.read(link: link.trimmed)
    }
}

/// 安装和更新共用的确认页。按钮固定在底部，权限再多也不用滚到最后才能决定
private struct ModInstallSheet: View {
    let candidate: ModCandidate
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var granted: Set<String>

    init(candidate: ModCandidate) {
        self.candidate = candidate
        _granted = State(initialValue: Set(candidate.info.rights.filter(\.isGranted).map(\.id)))
    }

    var body: some View {
        // 盖在确认页上面看文件，看完回来刚才的选择都还在
        NavigationStack { page.toolbar(.hidden, for: .navigationBar) }.presentationDragIndicator(.visible)
    }

    private var page: some View {
        let mod = candidate.info
        return Form {
            Section {
                ModIdentity(mod: mod)
                if !mod.summary.isEmpty { Text(verbatim: mod.summary).font(.subheadline) }
            }
            Section {
                note("模组由第三方编写，未经 NeriPlayer 审核。它只能做你允许的事")
                if mod.isScript { note("洛雪音源脚本没有权限声明，按它的规则需要能访问任意网址。它看不到你的登录信息和文件，也不能访问局域网") }
                if !candidate.newHosts.isEmpty { note("这次更新后还会访问：\(candidate.newHosts.formatted(.list(type: .and)))", isWarning: true) }
            }
            if candidate.contents.isPackage {
                NavigationLink { ModFilesPage(contents: candidate.contents) } label: {
                    Label {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("文件")
                            Text(verbatim: candidate.contents.summary).font(.footnote).foregroundStyle(.secondary)
                        }
                    } icon: { Image(systemName: "folder") }
                }
            }
            if mod.rights.isEmpty { Section("权限") { Text("这个模组不需要任何权限").foregroundStyle(.secondary) } }
            rights(mod.rights.filter(\.isRisky), title: "需要留意", footer: "这几项影响比较大，默认没有打开。用不到的功能可以先不给，以后在模组详情里也能改。")
            rights(mod.rights.filter { !$0.isRisky }, title: "一般权限", footer: nil)
        }
        .safeAreaInset(edge: .bottom) {
            HStack(spacing: 12) {
                Button { dismiss() } label: { Text("取消").frame(maxWidth: .infinity).padding(.vertical, 6) }.buttonStyle(.bordered)
                Button {
                    dismiss()
                    app.mods.install(candidate, granted: granted)
                } label: { Text(candidate.isUpdate ? "更新" : "安装").fontWeight(.semibold).frame(maxWidth: .infinity).padding(.vertical, 6) }.buttonStyle(.borderedProminent)
            }
            .buttonBorderShape(.capsule)
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .background(.bar)
        }
    }

    private func note(_ text: LocalizedStringKey, isWarning: Bool = false) -> some View {
        Label { Text(text) } icon: { Image(systemName: "shield") }.font(.footnote).foregroundStyle(isWarning ? AnyShapeStyle(.orange) : AnyShapeStyle(.secondary))
    }

    @ViewBuilder
    private func rights(_ rights: [ModRight], title: LocalizedStringKey, footer: LocalizedStringKey?) -> some View {
        if !rights.isEmpty {
            Section {
                ModRightRows(rights: rights, hosts: candidate.info.hosts) { right in
                    .init(get: { granted.contains(right.id) }, set: { if $0 { granted.insert(right.id) } else { granted.remove(right.id) } })
                }
            } header: { Text(title) } footer: { if let footer, !candidate.isUpdate { Text(footer) } }
        }
    }
}

struct ModIdentity: View {
    let mod: ModInfo

    var body: some View {
        HStack(spacing: 14) {
            ModTile(look: mod.look, size: 56)
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: mod.name).font(.title3.weight(.semibold)).lineLimit(2)
                Text(verbatim: mod.byline).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }
}
