import NeriCore
import SwiftUI
import WebKit

/// 连续两次打不开以后看到的页面：能拿走日志和歌单，能重置设置和登录，再试着正常打开
struct SafeModeView: View {
    let resume: () -> Void

    private enum Question: Identifiable { case settings, logins; var id: Self { self } }

    @State private var crashes: [URL] = []
    @State private var exported: URL?
    @State private var isExporting = false
    @State private var question: Question?
    @State private var note: LocalizedStringKey?
    @State private var modsNote: LocalizedStringKey?
    /// 上次没打开成的时候正好在起作用的模组
    @State private var suspects: [String] = []

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(alignment: .leading, spacing: 10) {
                        Image(systemName: "lifepreserver").font(.system(size: 34, weight: .medium)).foregroundStyle(.tint).accessibilityHidden(true)
                        Text("上两次都是刚打开就退出了，这次先不加载其余部分。").font(.subheadline).foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 6)
                }
                Section {
                    Button("恢复正常启动", systemImage: "arrow.clockwise") {
                        LaunchGuard.resume()
                        resume()
                    }
                } footer: { Text("如果还是打不开，下次会再回到这里。") }
                Section {
                    if !suspects.isEmpty {
                        Button("停用这些模组", systemImage: "puzzlepiece.extension") { turnOffMods(onlySuspects: true) }
                    }
                    Button("停用全部模组", systemImage: "puzzlepiece.extension") { turnOffMods(onlySuspects: false) }
                } header: {
                    if !suspects.isEmpty { Text("崩溃时正在起作用：\(suspects.formatted(.list(type: .and)))").textCase(nil) }
                } footer: { if let modsNote { Text(modsNote) } else { Text("用了模组的话先试这个。设置都会留着，之后可以逐个打开。") } }
                Section {
                    Button { export() } label: {
                        HStack {
                            Label("导出歌单数据", systemImage: "square.and.arrow.up")
                            Spacer()
                            if isExporting { ProgressView() }
                        }
                    }
                    .disabled(isExporting)
                } header: { Text("导出本地数据") } footer: { Text("导出的文件以后可以在“备份与恢复”里导回来，安卓端也能用。") }
                if !crashes.isEmpty {
                    Section("异常退出记录") {
                        ForEach(crashes, id: \.self) { url in
                            ShareLink(item: url) { Label(url.deletingPathExtension().lastPathComponent, systemImage: "ladybug").foregroundStyle(Color.primary) }
                        }
                    }
                }
                Section {
                    Group {
                        Button("重置所有设置项", systemImage: "slider.horizontal.3", role: .destructive) { question = .settings }
                        Button("清空 Cookie 并重置登录", systemImage: "person.crop.circle.badge.xmark", role: .destructive) { question = .logins }
                    }
                    .labelStyle(.destructive)
                } footer: { if let note { Text(note) } else { Text("歌单和下载的歌不受影响。") } }
            }
            .navigationTitle("安全模式")
            .fileMover(isPresented: .init(get: { exported != nil }, set: { if !$0 { exported = nil } }), file: exported) { _ in }
            .alert(question == .settings ? "确认重置所有设置项？" : "确认重置登录状态？", isPresented: .init(get: { question != nil }, set: { if !$0 { question = nil } }), presenting: question) { question in
                Button("重置", role: .destructive) { if question == .settings { resetSettings() } else { resetLogins() } }
                Button("取消", role: .cancel) {}
            } message: { question in
                Text(question == .settings ? "将所有应用设置恢复为默认值，不会清除登录状态和 Cookie。" : "此操作会清空本机保存的 Cookie 和网页登录存储，之后需要重新登录。")
            }
        }
        .onAppear { crashes = AppLog.crashes() }
        .task {
            let home = ModsConfig.home(in: .applicationSupportDirectory)
            suspects = await Task.detached { ModsKt.modsInUseAtCrash(homePath: home) }.value
        }
    }

    private func export() {
        isExporting = true
        Task {
            defer { isExporting = false }
            let target = URL.temporaryDirectory.appending(path: "NeriPlayer.json")
            try? FileManager.default.removeItem(at: target)
            do {
                try await AppModel.sharedCore.backup.export(path: target.path)
                exported = target
            } catch { note = "导出失败，歌单文件可能已经损坏。" }
        }
    }

    private func turnOffMods(onlySuspects: Bool) {
        Task {
            let home = ModsConfig.home(in: .applicationSupportDirectory)
            guard let count = await Task.detached(operation: {
                try? onlySuspects ? ModsKt.turnOffSuspectedMods(homePath: home) : ModsKt.turnOffAllMods(homePath: home)
            }).value else {
                modsNote = "没能停用，可能是存储空间不够。"
                return
            }
            suspects = []
            // 停用的模组换过的字也不用了，还在用的几个读出来以后会再换
            ReplacedTexts.forget()
            modsNote = count == 0 ? "没有正在用的模组" : "已停用 \(Int(count)) 个模组"
        }
    }

    private func resetSettings() {
        AppSettings().reset()
        note = "所有设置项已重置"
    }

    private func resetLogins() {
        // 自己的音乐服务器和同步账号不动
        for name in PlatformLogins.shared.names { KeychainVault().write(name: name, value: nil) }
        note = "Cookie 和登录状态已重置"
        Task { await WKWebsiteDataStore.default().removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) }
    }
}
