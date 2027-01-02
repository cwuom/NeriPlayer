import NeriCore
import SwiftUI

extension ModContents: @retroactive @unchecked Sendable {}
extension ModFileEntry: @retroactive @unchecked Sendable {}
extension ModCodeLine: @retroactive @unchecked Sendable {}

extension ModContents {
    var summary: String { modFilesSummary(count: Int(fileCount), bytes: sizeBytes) }
}

/// “12 个文件 · 340 KB”
func modFilesSummary(count: Int, bytes: Int64) -> String {
    [String(localized: "\(count) 个文件"), bytes.formatted(.byteCount(style: .file))].joined(separator: " · ")
}

/// 装着的这一份。单个脚本直接看代码，几个文件的先列出来
struct ModCodePage: View {
    let mod: ModInfo
    @Environment(AppModel.self) private var app
    @State private var contents: ModContents?
    @State private var failure: ErrorKind?
    @State private var attempt = 0

    var body: some View {
        Group {
            if let failure, contents == nil {
                FailureView(kind: failure) {
                    self.failure = nil
                    attempt += 1
                }
            } else if let contents {
                if contents.isPackage { ModFilesPage(contents: contents) } else if let entry = contents.folders.first?.files.first { ModFilePage(entry: entry, contents: contents, title: "源码") }
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .toolbar {
            if let contents { ToolbarItem(placement: .primaryAction) { share(contents) } }
        }
        .task(id: "\(mod.version)\(mod.name) \(attempt)") {
            do { contents = try await app.mods.core.files(id: mod.id) } catch {
                guard !error.isCancellation, !Task.isCancelled else { return }
                if contents == nil { failure = error.kind } else { app.report(error) }
            }
        }
    }

    private func share(_ contents: ModContents) -> some View {
        Menu("分享或导出", systemImage: "square.and.arrow.up") {
            Button { app.mods.export(mod) } label: {
                Text(contents.isPackage ? "分享 ZIP" : "分享脚本")
                if contents.isPackage { Text("全部文件放进一个 ZIP，拿到就能直接安装") }
                Image(systemName: contents.isPackage ? "doc.zipper" : "doc.text")
            }
            Button { app.mods.export(mod, forEditor: true) } label: {
                Text("附带电脑上用的文件")
                Text("用 VS Code 这类编辑器打开就有补全和检查")
                Image(systemName: "laptopcomputer")
            }
        }
    }
}

/// 模组里有哪些文件，一个文件夹一组。安装前的确认页里也看得到
struct ModFilesPage: View {
    let contents: ModContents
    @State private var search = ""

    var body: some View {
        let folders = shown
        List {
            ForEach(folders, id: \.path) { folder in
                Section {
                    ForEach(folder.files, id: \.path) { file in
                        NavigationLink { ModFilePage(entry: file, contents: contents).pageBackdrop() } label: { ModFileRow(file: file) }
                    }
                } header: {
                    if !folder.path.isEmpty {
                        HStack {
                            Label { Text(verbatim: folder.path) } icon: { Image(systemName: "folder") }
                            Spacer()
                            Text(folder.files.count, format: .number).monospacedDigit().foregroundStyle(.tertiary)
                        }
                        .textCase(nil)
                    }
                }
            }
        }
        .overlay { if folders.isEmpty { ContentUnavailableView.search(text: search) } }
        .searchable(text: $search, prompt: Text("搜索文件"))
        .navigationTitle("文件")
        .navigationSubtitleIfAvailable(contents.summary)
        .navigationBarTitleDisplayMode(.inline)
    }

    private var shown: [ModFolder] {
        guard !search.trimmed.isEmpty else { return contents.folders }
        let filter = TextFilter(query: search)
        return contents.folders.compactMap { folder in
            let files = folder.files.filter { filter.matches(texts: [$0.path]) }
            return files.isEmpty ? nil : ModFolder(path: folder.path, files: files)
        }
    }
}

private struct ModFileRow: View {
    let file: ModFileEntry

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: file.kind.symbol).font(.callout).foregroundStyle(file.kind.color).frame(width: 26)
            Text(verbatim: file.name).font(.subheadline.monospaced()).lineLimit(1).truncationMode(.middle)
            Spacer(minLength: 8)
            Text(file.sizeBytes, format: .byteCount(style: .file)).font(.footnote).foregroundStyle(.secondary).monospacedDigit()
        }
        .accessibilityElement(children: .combine)
    }
}

/// 只看不改：图片画出来，文字一行行列出来，别的只说种类和大小
struct ModFilePage: View {
    let entry: ModFileEntry
    let contents: ModContents
    var title: LocalizedStringKey?
    @Environment(AppModel.self) private var app
    @State private var lines: [ModCodeLine]?
    @State private var picture: UIImage?
    @State private var isRead = false

    var body: some View {
        Group {
            if entry.isText {
                if let lines { code(lines) } else { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
            } else if let picture {
                image(picture)
            } else if isRead {
                ContentUnavailableView { Label { Text(verbatim: entry.name) } icon: { Image(systemName: entry.kind.symbol) } } description: { Text("这种文件没有预览") }
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .navigationTitle(title.map { Text($0) } ?? Text(verbatim: entry.name))
        .navigationSubtitleIfAvailable(entry.sizeBytes.formatted(.byteCount(style: .file)))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if entry.isText { ToolbarItem(placement: .secondaryAction) { Button("复制全部", systemImage: "doc.on.doc") { copyText(contents.text(path: entry.path), app: app) } } }
        }
        .task(id: entry.path) { await read() }
    }

    private func read() async {
        let (path, contents) = (entry.path, contents)
        if entry.isText {
            lines = await Task.detached(priority: .userInitiated) { contents.lines(path: path) }.value
        } else if entry.kind == .picture {
            picture = await Task.detached(priority: .userInitiated) { contents.data(path: path).flatMap(UIImage.init(data:))?.preparingForDisplay() }.value
        }
        isRead = true
    }

    private func image(_ picture: UIImage) -> some View {
        ScrollView {
            VStack(spacing: 12) {
                Image(uiImage: picture).resizable().scaledToFit().frame(maxWidth: picture.size.width * picture.scale, maxHeight: 460)
                    .background(.fill.quaternary).clipShape(.rect(cornerRadius: 16, style: .continuous))
                Text(verbatim: "\(Int(picture.size.width * picture.scale)) × \(Int(picture.size.height * picture.scale))").font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
            }
            .frame(maxWidth: .infinity)
            .padding(20)
        }
    }

    private func code(_ lines: [ModCodeLine]) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 2) {
                ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Text(verbatim: "\(index + 1)").font(.caption2.monospacedDigit()).foregroundStyle(.tertiary).frame(minWidth: 30, alignment: .trailing).accessibilityHidden(true)
                        Text(line.styled).font(.footnote.monospaced()).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
            .padding(.vertical, 12)
            .padding(.leading, 6)
            .padding(.trailing, 16)
        }
    }
}

private extension ModCodeLine {
    var styled: AttributedString {
        var styled = AttributedString(text)
        for span in spans {
            let units = text.utf16
            guard let start = units.index(units.startIndex, offsetBy: Int(span.start), limitedBy: units.endIndex),
                  let end = units.index(units.startIndex, offsetBy: Int(span.end), limitedBy: units.endIndex),
                  let range = Range(start..<end, in: styled) else { continue }
            styled[range].foregroundColor = span.style.color
        }
        return styled
    }
}

private extension ModCodeStyle {
    var color: Color {
        switch self {
        case .comment: .secondary
        case .tag: .accentColor
        case .text: Color(light: 0x3C7A33, dark: 0xA9CF8E)
        case .number: Color(light: 0xA35A0A, dark: 0xE0B070)
        default: Color(light: 0x7A3FA0, dark: 0xC9A5E8)
        }
    }
}

private extension ModFileKind {
    var symbol: String {
        switch self {
        case .code: "chevron.left.forwardslash.chevron.right"
        case .data: "curlybraces"
        case .words: "character.bubble"
        case .shader: "circle.lefthalf.filled"
        case .web: "globe"
        case .picture: "photo"
        case .sound: "waveform"
        case .font: "textformat"
        default: "doc"
        }
    }

    var color: Color {
        switch self {
        case .code: .orange
        case .data: .blue
        case .words: .teal
        case .shader: .purple
        case .web: .indigo
        case .picture: .green
        case .sound: .pink
        default: .secondary
        }
    }
}

extension View {
    /// 标题下面的一行小字，旧系统上没有这个位置
    @ViewBuilder
    func navigationSubtitleIfAvailable(_ text: String) -> some View {
        if #available(iOS 26, *) { navigationSubtitle(Text(verbatim: text)) } else { self }
    }
}
