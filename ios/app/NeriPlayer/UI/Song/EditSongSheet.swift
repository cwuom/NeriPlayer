import NeriCore
import PhotosUI
import SwiftUI

/// 改歌名、歌手和封面。平台上的歌不会动；这台设备上有文件的，可以选择一起写进文件
struct EditSongSheet: View {
    let song: Song
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @ScaledMetric(relativeTo: .body) private var labelWidth = 62.0
    @State private var original: Song?
    @State private var edit: SongEdit?
    @State private var title = ""
    @State private var artist = ""
    @State private var cover: String?
    @State private var picked: PhotosPickerItem?
    @State private var isAskingLink = false
    @State private var link = ""
    @State private var isMatching = false
    @State private var target: SongFileWriter.Target?
    @State private var asksWhere = false
    @State private var isSaving = false
    @State private var failure: LocalizedStringResource?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    VStack(spacing: 16) {
                        CoverImage(reference: cover, size: 168, cornerRadius: 16)
                            .shadow(color: .black.opacity(0.16), radius: 14, y: 8)
                            .animation(Motion.gentle, value: cover)
                        coverMenu
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                Section {
                    field("歌名", text: $title, original: original?.title)
                    field("歌手名", text: $artist, original: original?.artist)
                } footer: {
                    if target == nil {
                        Text("只改你自己看到的样子，平台上的歌不会动。开了同步的话，其他设备也会跟着改。")
                    } else {
                        Text("平台上的歌不会动。保存时可以选要不要一起写进这台设备上的文件。")
                    }
                }
                if let failure {
                    Section {
                        Button("重试", systemImage: "arrow.clockwise") { Task { await load() } }
                    } header: { Text("原来的信息没有载入，暂时不能保存") } footer: { Text(failure) }
                }
                Section {
                    Button("按歌名自动补全", systemImage: "text.magnifyingglass") { isMatching = true }
                    if let keptCover, cover != keptCover {
                        Button("换回文件原来的封面", systemImage: "photo.badge.arrow.down") { cover = keptCover }
                    }
                    if hasChanges {
                        Button("恢复原样", systemImage: "arrow.uturn.backward", role: .destructive, action: restore).labelStyle(.destructive)
                    }
                }
            }
            .navigationTitle("编辑歌曲信息")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if isSaving {
                        ProgressView()
                    } else {
                        Button("保存") { if target != nil, isDirty { asksWhere = true } else { save(toFile: false) } }
                            .disabled(original == nil || title.trimmed.isEmpty)
                            .confirmationDialog("要一起写进文件吗？", isPresented: $asksWhere, titleVisibility: .visible) {
                                Button("写进文件") { save(toFile: true) }
                                Button("只在应用里改") { save(toFile: false) }
                            } message: { Text("写进文件后，拷到别处也是改过的样子。") }
                    }
                }
            }
            .navigationDestination(isPresented: $isMatching) {
                SongMatchPage(keyword: [title, artist].map(\.trimmed).filter { !$0.isEmpty }.joined(separator: " ")) { found in
                    title = found.title
                    artist = found.artist
                    if let reference = found.coverUrl { cover = reference }
                    isMatching = false
                }
            }
        }
        .task { await load() }
        .onChange(of: picked) { _, item in
            guard let item else { return }
            app.perform {
                guard let data = try await item.loadTransferable(type: Data.self), let reference = await LocalLibrary.storeCover(data) else { return }
                cover = reference
            }
        }
        .alert("图片链接", isPresented: $isAskingLink) {
            TextField("https://", text: $link).textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL)
            Button("取消", role: .cancel) {}
            Button("使用") {
                guard let url = URL(string: link.trimmed), url.scheme?.hasPrefix("http") == true else {
                    return app.show("这个链接打不开，要以 https:// 开头", symbol: "exclamationmark.triangle")
                }
                cover = url.absoluteString
            }
        }
        .interactiveDismissDisabled(isDirty)
    }

    private var coverMenu: some View {
        HStack(spacing: 12) {
            PhotosPicker(selection: $picked, matching: .images) { Label("选照片", systemImage: "photo") }
            Button("用链接", systemImage: "link") {
                link = cover.flatMap { $0.hasPrefix("http") ? $0 : nil } ?? ""
                isAskingLink = true
            }
        }
        .font(.subheadline.weight(.medium))
        .buttonStyle(.bordered)
        .buttonBorderShape(.capsule)
    }

    /// 批量换封面之前留下的那张
    private var keptCover: String? {
        let reference = LocalLibrary.coverScheme + LocalLibrary.originalCover(of: song.key) + ".jpg"
        return LocalLibrary.coverURL(reference).flatMap { FileManager.default.fileExists(atPath: $0.path) ? reference : nil }
    }

    private func field(_ name: LocalizedStringKey, text: Binding<String>, original: String?) -> some View {
        HStack {
            Text(name).foregroundStyle(.secondary).frame(width: labelWidth, alignment: .leading)
            TextField(name, text: text, axis: .vertical).lineLimit(1...3)
            if let original, original != text.wrappedValue {
                Button("还原", systemImage: "arrow.uturn.backward") { text.wrappedValue = original }
                    .labelStyle(.iconOnly).buttonStyle(.borderless).foregroundStyle(.secondary)
            }
        }
    }

    private var hasChanges: Bool {
        guard let original else { return false }
        return title != original.title || artist != original.artist || cover != original.coverUrl
    }

    private var isDirty: Bool { title != song.title || artist != song.artist || cover != song.coverUrl }

    private func load() async {
        // 重试时已经改过的字要留着
        if failure == nil { (title, artist, cover) = (song.title, song.artist, song.coverUrl) }
        do {
            original = try await app.core.details.original(song: song)
            failure = nil
        } catch { failure = error.kind.text }
        edit = try? await app.core.details.edit(song: song)
        target = await writer.target(of: song)
    }

    private var writer: SongFileWriter { SongFileWriter(app) }

    private func restore() {
        guard let original else { return }
        withAnimation(Motion.gentle) { (title, artist, cover) = (original.title, original.artist, original.coverUrl) }
    }

    private func save(toFile: Bool) {
        guard let original, !isSaving else { return }
        let change = SongEdit(
            title: title.trimmed == original.title ? nil : title.trimmed,
            artist: artist.trimmed == original.artist ? nil : artist.trimmed,
            coverUrl: cover == original.coverUrl ? nil : cover,
            lyric: edit?.lyric, translation: edit?.translation, romanization: edit?.romanization,
            lyricOffsetMs: edit?.lyricOffsetMs ?? 0, lyricSource: edit?.lyricSource, lyricSongId: edit?.lyricSongId
        )
        let newCover = cover == song.coverUrl ? nil : cover
        isSaving = true
        app.perform {
            defer { isSaving = false }
            _ = try await app.core.details.save(song: song, edit: change)
            guard toFile, let target else {
                app.show("已保存")
                return dismiss()
            }
            let isWritten = (try? await writer.write(title: title.trimmed, artist: artist.trimmed, cover: newCover, of: song, to: target)) ?? false
            if isWritten { app.show("已保存，也写进了文件") } else { app.show("已保存。这个文件写不进去，只在应用里改了") }
            dismiss()
        }
    }
}

/// 从平台搜到的歌里挑一首，拿它的歌名、歌手和封面
private struct SongMatchPage: View {
    @State private var keyword: String
    let pick: (Song) -> Void
    @Environment(AppModel.self) private var app
    @State private var state = Loadable<[Song]>.loading

    init(keyword: String, pick: @escaping (Song) -> Void) {
        _keyword = State(initialValue: keyword)
        self.pick = pick
    }

    var body: some View {
        List {
            switch state {
            case .loading: ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
            case .failed(let kind): FailureView(kind: kind) { Task { await search() } }.listRowBackground(Color.clear)
            case .ready(let songs) where songs.isEmpty: ContentUnavailableView.search(text: keyword).listRowBackground(Color.clear)
            case .ready(let songs):
                ForEach(songs, id: \.key) { found in
                    Button { pick(found) } label: { SongRow(song: found, showsDuration: true, isSelecting: true) {} }
                }
            }
        }
        .listStyle(.plain)
        .searchable(text: $keyword, placement: .navigationBarDrawer(displayMode: .always), prompt: "歌名、歌手")
        .onSubmit(of: .search) { Task { await search() } }
        .navigationTitle("选一首对得上的")
        .navigationBarTitleDisplayMode(.inline)
        .task { await search() }
    }

    private func search() async {
        let text = keyword.trimmed
        guard !text.isEmpty else { return state = .ready([]) }
        state = .loading
        do {
            state = .ready(try await app.core.catalog.search(platform: .netease, keyword: text, kind: .songs, page: 0, cursor: nil, serverId: nil).songs)
        } catch {
            if !error.isCancellation { state = .failed(error.kind) }
        }
    }
}
