import NeriCore
import SwiftUI
import UniformTypeIdentifiers

/// 备份与恢复：歌单文件和安卓通用，设置文件只给 iPhone 和 iPad 用
struct BackupPage: View {
    @Environment(AppModel.self) private var app
    @State private var exported: URL?
    @State private var importing = Kind.library
    @State private var picksFile = false
    @State private var showsPassword = false
    /// 选好了、还在等密码的设置文件
    @State private var locked: Data?
    @State private var password = ""
    @State private var isWorking = false

    private enum Kind { case library, settings }

    var body: some View {
        Form {
            Section {
                NavigationLink(value: Route.sync) { Label("多设备同步", systemImage: "arrow.triangle.2.circlepath") }
            } footer: { Text("想让几台设备一直保持一致，用同步更省事。下面的文件适合换手机或留个底。") }
            Section {
                Button("导出歌单和听歌记录", systemImage: "square.and.arrow.up") { exportLibrary() }
                Button("从备份恢复", systemImage: "square.and.arrow.down") { pick(.library) }
            } header: { Text("歌单和记录") } footer: { Text("和安卓端的歌单备份是同一种文件，两边可以互相导入。恢复时只会添加，不会删掉现在有的。导入到这台设备的本地歌曲不在备份里，换手机时要另外拷贝。") }
            Section {
                Button("导出设置", systemImage: "square.and.arrow.up") { showsPassword = true }
                Button("导入设置", systemImage: "square.and.arrow.down") { pick(.settings) }
            } header: { Text("设置") } footer: { Text("设了密码才会把账号、音乐服务器和同步的登录信息一起放进去。背景图片不在里面。") }
        }
        .disabled(isWorking)
        .overlay { if isWorking { ProgressView().controlSize(.large).padding(28).background(.regularMaterial, in: .rect(cornerRadius: 18)) } }
        .navigationTitle("备份与恢复")
        .navigationBarTitleDisplayMode(.inline)
        .fileMover(isPresented: .init(get: { exported != nil }, set: { if !$0 { exported = nil } }), file: exported) { result in
            switch result {
            case .success: app.show("已存好")
            case .failure(let error): complain(error)
            }
        }
        .filePicker(isPresented: $picksFile, types: [.json, .plainText, .data]) { url in
            if importing == .library { restoreLibrary(url) } else { openSettings(url) }
        }
        .sheet(isPresented: $showsPassword) { ExportSettingsSheet { exportSettings(password: $0) } }
        .alert("输入文件密码", isPresented: .init(get: { locked != nil }, set: { if !$0 { locked = nil; password = "" } }), presenting: locked) { data in
            SecureField("密码", text: $password)
            Button("取消", role: .cancel) {}
            Button("导入") { importSettings(data, password: password) }
        } message: { _ in Text("导出这份设置时加了密码。") }
    }

    private func pick(_ kind: Kind) {
        importing = kind
        picksFile = true
    }

    /// 文件没存成或者读不出来。自己点了取消时不用说
    private func complain(_ error: any Error) {
        guard (error as? CocoaError)?.code != .userCancelled else { return }
        app.report(error)
    }

    private func work(_ body: @escaping () async throws -> Void) {
        isWorking = true
        Task {
            defer { isWorking = false }
            do { try await body() } catch let error as SettingsFile.Failure {
                app.show(error.text, symbol: "exclamationmark.triangle")
            } catch { app.report(error) }
        }
    }

    private func file(_ name: String) -> URL { URL.temporaryDirectory.appending(path: "\(name)-\(TrafficMeter.name(of: .now)).json") }

    private func exportLibrary() {
        work {
            let target = file("NeriPlayer")
            try? FileManager.default.removeItem(at: target)
            try await app.core.backup.export(path: target.path)
            exported = target
        }
    }

    private func restoreLibrary(_ url: URL) {
        work {
            defer { PickedFile.discard(url) }
            guard let report = try await app.core.backup.restore(path: url.path) else {
                return app.show("这不是 NeriPlayer 的歌单备份", symbol: "doc.questionmark")
            }
            if report.createdPlaylists + report.addedSongs == 0 {
                app.show("备份里的歌单和歌这里都有了", symbol: "info.circle")
            } else {
                app.show("新建了 \(Int(report.createdPlaylists)) 张歌单，加进 \(Int(report.addedSongs)) 首歌")
            }
        }
    }

    private func exportSettings(password: String?) {
        work {
            let logins = password == nil ? nil : try await app.core.logins.export()
            let data = try await Self.seal(JSONSerialization.data(withJSONObject: app.settings.archive()), logins: logins, password: password)
            let target = file("NeriPlayer-settings")
            try data.write(to: target, options: [.atomic, .completeFileProtection])
            exported = target
        }
    }

    private func openSettings(_ url: URL) {
        defer { PickedFile.discard(url) }
        guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size < 4 << 20, let data = try? Data(contentsOf: url) else {
            return app.show(SettingsFile.Failure.unreadable.text, symbol: "exclamationmark.triangle")
        }
        do {
            apply(try SettingsFile.read(data, password: nil))
        } catch SettingsFile.Failure.needsPassword { locked = data } catch { app.show(SettingsFile.Failure.unreadable.text, symbol: "exclamationmark.triangle") }
    }

    private func importSettings(_ data: Data, password: String) {
        work {
            let opened = try await Self.unseal(data, password: password)
            let settings = (try? JSONSerialization.jsonObject(with: opened.settings) as? [String: Any]) ?? [:]
            guard let logins = opened.logins else { return apply(.init(settings: settings)) }
            let before = try await app.core.logins.export(), mine = app.core.signedIn
            let rewind = Rewind(mine: mine, strangers: app.likesHold.strangers) { try await app.core.logins.rewind(text: before, imported: logins) }
            var isTakenBack = true
            do {
                try await app.likesHold.during {
                    do {
                        let restored = try await app.core.logins.restore(text: logins)
                        app.likesHold.release(app.core.signedIn(from: restored), signedIn: app.core.signedIn)
                    } catch {
                        // 只换了一半的账号比没换更糟，全部换回来
                        isTakenBack = await takeBack(rewind)
                        throw error
                    }
                }
            } catch {
                // 没能全换回来的已经说过了，那句更要紧
                if isTakenBack { throw error }
                return
            }
            apply(.init(settings: settings), rewind: rewind)
        }
    }

    /// `mine` 是导入之前登录着的，其中 `strangers` 是更早一次导入没能换回去的
    private struct Rewind {
        var mine: Set<String>
        var strangers: Set<String>
        var run: () async throws -> Void
    }

    /// 把导入之前的账号换回来。有的没能换回来时自动同步先停着，可以接着再换
    private func takeBack(_ rewind: Rewind) async -> Bool {
        defer { app.likesHold.keep(rewind.strangers, signedIn: app.core.signedIn) }
        do { try await app.likesHold.takeBack(app.core.signedIn.subtracting(rewind.mine), rewind.run) } catch {
            AppLog.app.error("could not undo an import: \(error.localizedDescription, privacy: .public)")
            app.show("有的账号没能换回来，自动同步先停着", symbol: "exclamationmark.triangle", action: .init(title: "重试") {
                Task { if await takeBack(rewind) { app.show("已换回原来的设置", symbol: "arrow.uturn.backward") } }
            })
            return false
        }
        return true
    }

    /// 文件里有账号时，`rewind` 把登录信息换回导入之前的
    private func apply(_ content: SettingsFile.Content, rewind: Rewind? = nil) {
        let before = app.settings.copy()
        app.likesHold.start()
        app.settings.restore(content.settings)
        app.settingsRestored()
        app.show("设置已导入", action: .init(title: "撤销") {
            Task {
                let isTakenBack = if let rewind { await takeBack(rewind) } else { true }
                // 账号没能全换回来时，设置照样要换
                app.settings.take(from: before)
                app.settingsRestored()
                if isTakenBack { app.show("已换回原来的设置", symbol: "arrow.uturn.backward") }
            }
        })
    }

    // 生成钥匙要算一小会儿，不能卡住界面
    @concurrent
    private static func seal(_ settings: Data, logins: String?, password: String?) async throws -> Data {
        let values = try JSONSerialization.jsonObject(with: settings) as? [String: Any] ?? [:]
        return try SettingsFile.write(.init(settings: values, logins: logins), password: password)
    }

    @concurrent
    private static func unseal(_ data: Data, password: String) async throws -> (settings: Data, logins: String?) {
        let content = try SettingsFile.read(data, password: password)
        return (try JSONSerialization.data(withJSONObject: content.settings), content.logins)
    }
}

private extension SettingsFile.Failure {
    var text: LocalizedStringResource {
        switch self {
        case .unreadable: "这不是 NeriPlayer 的设置文件"
        case .needsPassword: "这个文件要输入密码"
        case .wrongPassword: "密码不对，或者文件损坏了"
        }
    }
}

private struct ExportSettingsSheet: View {
    let export: (String?) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var usesPassword = false
    @State private var password = ""
    @State private var repeated = ""

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Toggle("加密码，连同登录信息一起导出", isOn: $usesPassword)
                    if usesPassword {
                        SecureField("密码", text: $password).textContentType(.newPassword)
                        SecureField("再输一遍", text: $repeated).textContentType(.newPassword)
                    }
                } footer: {
                    if !usesPassword {
                        Text("只包含设置，不含任何账号。")
                    } else if !repeated.isEmpty, repeated != password {
                        Text("两次输入的密码不一样").foregroundStyle(.red)
                    } else {
                        Text("至少 \(SettingsFile.minimumPassword) 个字符。密码不会保存，忘了就打不开这份文件。拿到文件和密码的人能登录你的账号，别发给别人。")
                    }
                }
            }
            .animation(Motion.gentle, value: usesPassword)
            .navigationTitle("导出设置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("导出") {
                        dismiss()
                        export(usesPassword ? password : nil)
                    }
                    .disabled(usesPassword && (password.count < SettingsFile.minimumPassword || password != repeated))
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}
