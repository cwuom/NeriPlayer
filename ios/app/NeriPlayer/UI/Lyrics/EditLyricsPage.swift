import NeriCore
import SwiftUI

/// 直接改歌词文本。带时间的行保留 [分:秒] 标记，也可以粘贴一份纯文字
struct EditLyricsPage: View {
    enum Part: CaseIterable, Identifiable {
        case lyric, translation, romanization
        var id: Self { self }
        var title: LocalizedStringKey {
            switch self {
            case .lyric: "原文"
            case .translation: "翻译"
            case .romanization: "音译"
            }
        }
    }

    let song: Song
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var part = Part.lyric
    @State private var texts: [Part: String] = [:]
    @State private var original: [Part: String]?
    @State private var opened: LyricTexts?
    @State private var asksReset = false
    @State private var asksToLeave = false
    @State private var failure: ErrorKind?
    @State private var attempt = 0
    @State private var hasFile = false
    @State private var asksWhere = false
    @State private var isSaving = false
    @FocusState private var isTyping: Bool

    var body: some View {
        VStack(spacing: 0) {
            Picker("歌词内容", selection: $part) { ForEach(Part.allCases) { Text($0.title).tag($0) } }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
            if let failure {
                FailureView(kind: failure) { attempt += 1 }.frame(maxHeight: .infinity)
            } else if original == nil {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                TextEditor(text: .init(get: { texts[part] ?? "" }, set: { texts[part] = $0 }))
                    .font(.callout.monospaced())
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .focused($isTyping)
                    .padding(.horizontal, 12)
                    .overlay(alignment: .topLeading) {
                        if (texts[part] ?? "").isEmpty {
                            Text("[00:12.50]一行一句，前面是开始的时间").font(.callout.monospaced()).foregroundStyle(.tertiary).padding(.horizontal, 17).padding(.top, 8).allowsHitTesting(false)
                        }
                    }
            }
        }
        // 存的是点下去那一刻的内容，这时再打的字会丢
        .disabled(isSaving)
        .navigationTitle("编辑歌词")
        .navigationBarBackButtonHidden(isDirty)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if isDirty {
                ToolbarItem(placement: .cancellationAction) {
                    Button("返回", systemImage: "chevron.backward") { asksToLeave = true }
                        .confirmationDialog("放弃这次的修改？", isPresented: $asksToLeave, titleVisibility: .visible) {
                            Button("放弃修改", role: .destructive) { dismiss() }
                            Button("继续编辑", role: .cancel) {}
                        }
                }
            }
            ToolbarItem(placement: .confirmationAction) { 
                Button("保存") { if hasFile { asksWhere = true } else { save(to: nil) } }
                    .disabled(original == nil || texts == original || isSaving)
                    .confirmationDialog("歌词存到哪里？", isPresented: $asksWhere, titleVisibility: .visible) {
                        Button("写进音频文件") { save(to: .embedded) }
                        Button("存成旁边的 .lrc 文件") { save(to: .sidecar) }
                        Button("只在应用里改") { save(to: nil) }
                    }
            }
            ToolbarItem(placement: .secondaryAction) { Button("恢复平台的歌词", systemImage: "arrow.uturn.backward", role: .destructive) { asksReset = true }.disabled(isSaving) }
            ToolbarItemGroup(placement: .keyboard) { Spacer(); Button("收起键盘", systemImage: "keyboard.chevron.compact.down") { isTyping = false } }
        }
        .alert("恢复平台的歌词？", isPresented: $asksReset) {
            Button("恢复", role: .destructive) { finish("已恢复") { try await app.core.lyrics.reset(song: song); return nil } }
            Button("取消", role: .cancel) {}
        } message: { Text("你换过的歌词和做过的修改都会去掉。") }
        .interactiveDismissDisabled(isDirty)
        .task(id: attempt) {
            guard original == nil else { return }
            failure = nil
            let embedded = await app.local.lyrics(for: song)
            do {
                var found = try await app.core.lyrics.texts(song: song, embedded: embedded)
                if found.lyric.isEmpty, let kept = await app.local.downloadedLyrics(for: song) { found = try await app.core.lyrics.texts(song: song, embedded: kept) }
                opened = found
                texts = [.lyric: found.lyric, .translation: found.translation, .romanization: found.romanization]
            } catch {
                if !Task.isCancelled { failure = error.kind }
                return
            }
            original = texts
            hasFile = await writer.target(of: song) != nil
        }
    }

    private var isDirty: Bool { original != nil && texts != original }

    private var writer: SongFileWriter { SongFileWriter(app) }

    private func save(to place: SongFileWriter.Lyrics?) {
        let edited = LyricTexts(lyric: texts[.lyric] ?? "", translation: texts[.translation] ?? "", romanization: texts[.romanization] ?? "", source: opened?.source)
        finish("已保存") {
            let saved = try await app.core.lyrics.save(song: song, texts: edited, opened: opened)
            guard let place else { return nil }
            let isWritten = (try? await writer.write(saved, opened: opened, as: place, of: song)) ?? false
            return isWritten ? "已保存，也写进了文件" : "已保存。这个文件写不进去，只在应用里改了"
        }
    }

    /// `work` 可以换一句提示
    private func finish(_ message: LocalizedStringResource, _ work: @escaping () async throws -> LocalizedStringResource?) {
        isSaving = true
        app.perform {
            defer { isSaving = false }
            let other = try await work()
            app.lyrics.reload()
            app.show(other ?? message)
            dismiss()
        }
    }
}
